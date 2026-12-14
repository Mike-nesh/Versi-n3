package com.thapp.gamebooster.engines.vpn.relay

import com.thapp.gamebooster.core.net.FlowQosClass
import com.thapp.gamebooster.core.net.TcpFlowMachine
import com.thapp.gamebooster.core.net.TcpPacketCodec
import com.thapp.gamebooster.core.net.UidBandwidthLimiter
import java.io.Closeable
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@Suppress("LongParameterList")
class ProtectedTcpRelay(
    internal val protectSocket: (Socket) -> Boolean,
    internal val transportReady: () -> Boolean = { false },
    internal val permitFlow: (TcpPacketCodec.FlowKey) -> Boolean = { false },
    internal val classifyQos: (TcpPacketCodec.FlowKey) -> FlowQosClass = { FlowQosClass.Denied },
    internal val limiter: UidBandwidthLimiter? = null,
    internal val offerTunReply: (ByteBuffer, Int) -> Boolean = { _, _ -> false },
    internal val mtu: Int = TcpPacketCodec.MAX_PACKET_BYTES,
    internal val allowDscpHints: Boolean = false,
) : Closeable {
    init { require(mtu in MIN_IPV6_MTU..TcpPacketCodec.MAX_PACKET_BYTES) }

    data class Snapshot(
        val active: Boolean,
        val connections: Int,
        val opened: Long,
        val blocked: Long,
        val dropped: Long,
        val upstreamBytes: Long,
        val downstreamBytes: Long,
        val retransmissions: Long,
        val failedProtection: Long,
    )

    private val active = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    internal val waiting = ArrayBlockingQueue<TcpSlot>(TCP_QUEUE_DEPTH)
    internal val free = ArrayBlockingQueue<TcpSlot>(TCP_QUEUE_DEPTH)
    internal val syncConnectReply = ByteBuffer.allocateDirect(mtu)
    internal val connections = AtomicInteger(0)
    internal val opened = AtomicLong()
    internal val blocked = AtomicLong()
    internal val dropped = AtomicLong()
    internal val upstreamBytes = AtomicLong()
    internal val downstreamBytes = AtomicLong()
    internal val retransmissions = AtomicLong()
    internal val failedProtection = AtomicLong()
    @Volatile private var selector: Selector? = null
    @Volatile private var thread: Thread? = null

    init {
        repeat(TCP_QUEUE_DEPTH) { check(free.offer(TcpSlot(mtu))) }
    }

    @Synchronized
    fun start(): Boolean {
        if (closed.get()) return false
        if (active.get()) return true
        if (!runCatching { transportReady() }.getOrDefault(false)) return false
        val openedSelector = try {
            Selector.open()
        } catch (_: IOException) {
            return false
        }
        selector = openedSelector
        active.set(true)
        thread = Thread({ runSelector(openedSelector) }, "gb-vpn-tcp-selector")
            .apply { isDaemon = true; start() }
        return true
    }

    fun offerTunPacket(buffer: ByteBuffer, length: Int): Boolean {
        if (!active.get() || closed.get() ||
            length !in MIN_IPV4_TCP_PACKET_BYTES..mtu || length > buffer.limit()) return false
        val slot = free.poll() ?: run {
            dropped.incrementAndGet()
            return false
        }
        slot.length = length
        slot.data.clear()
        val src = buffer.duplicate()
        src.position(0)
        src.limit(length)
        slot.data.put(src)
        if (closed.get() || !active.get() || !waiting.offer(slot)) {
            recycleTcpSlot(slot)
            dropped.incrementAndGet()
            return false
        }
        runCatching { selector?.wakeup() }
        return true
    }

    fun readTcpRelayStats(): Snapshot = Snapshot(
        active.get(), connections.get(), opened.get(), blocked.get(),
        dropped.get(), upstreamBytes.get(), downstreamBytes.get(),
        retransmissions.get(), failedProtection.get(),
    )

    internal fun isTcpRelayReady(): Boolean =
        active.get() && !closed.get() && runCatching { transportReady() }.getOrDefault(false)

    private fun runSelector(openedSelector: Selector) {
        val loop = TcpLoopState(openedSelector, mtu)
        try {
            while (active.get()) {
                if (!isTcpRelayReady()) break
                openedSelector.select(SELECT_MILLIS)
                if (!isTcpRelayReady()) break
                drainTcpIncoming(loop)
                processSelectedTcpKeys(loop)
                maintainActiveTcpFlows(loop)
            }
        } catch (_: IOException) {
            dropped.incrementAndGet()
        } catch (_: RuntimeException) {
            dropped.incrementAndGet()
        } finally {
            active.set(false)
            loop.flows.values.forEach(::closeTcpFlow)
            loop.flows.clear()
            loop.flowsBySourcePort.clear()
            connections.set(0)
            while (true) recycleTcpSlot(waiting.poll() ?: break)
            runCatching { openedSelector.close() }
            selector = null
        }
    }

    private fun processSelectedTcpKeys(loop: TcpLoopState) {
        val iterator = loop.selector.selectedKeys().iterator()
        while (iterator.hasNext()) {
            val selected = iterator.next()
            iterator.remove()
            if (!selected.isValid) continue
            val flow = selected.attachment() as? TcpFlowState ?: continue
            processSingleTcpKey(selected, flow, loop)
        }
    }

    private fun processSingleTcpKey(
        selected: SelectionKey,
        flow: TcpFlowState,
        loop: TcpLoopState,
    ) {
        try {
            if (!runCatching { permitFlow(flow.id) }.getOrDefault(false)) {
                removeTcpFlow(loop.flows, loop.flowsBySourcePort, flow)
                blocked.incrementAndGet()
            } else {
                dispatchReadyTcpIo(selected, flow, loop)
                if (flow.machine.canRetire()) {
                    removeTcpFlow(loop.flows, loop.flowsBySourcePort, flow)
                } else if (selected.isValid) {
                    updateTcpInterest(flow)
                }
            }
        } catch (_: IOException) {
            if (flow.machine.phase == TcpFlowMachine.Phase.CONNECTING) {
                sendTcpConnectRefusal(flow.id, flow.machine.clientNext, loop.reply, loop.noPayload)
            }
            removeTcpFlow(loop.flows, loop.flowsBySourcePort, flow)
            dropped.incrementAndGet()
        } catch (_: RuntimeException) {
            removeTcpFlow(loop.flows, loop.flowsBySourcePort, flow)
            dropped.incrementAndGet()
        }
    }

    private fun dispatchReadyTcpIo(selected: SelectionKey, flow: TcpFlowState, loop: TcpLoopState) {
        if (selected.isConnectable) {
            finishTcpConnect(flow, loop.reply, loop.noPayload)
        } else {
            if (selected.isWritable) writeTcpToRemote(flow, loop.reply, loop.noPayload)
            if (selected.isValid && selected.isReadable) {
                readTcpFromRemote(flow, loop.reply, loop.noPayload)
            }
        }
    }

    private fun maintainActiveTcpFlows(loop: TcpLoopState) {
        val nowNano = System.nanoTime()
        val nowMillis = nowNano / NANOS_PER_MILLISECOND
        val expire = loop.flows.values.iterator()
        while (expire.hasNext()) {
            val flow = expire.next()
            if (!isTcpRelayReady() ||
                nowNano - flow.lastActivityNanos > IDLE_NANOS ||
                !checkTcpRetransmission(flow, nowMillis, loop.reply, loop.noPayload)) {
                unlinkTcpFromPortIndex(loop.flowsBySourcePort, flow)
                closeTcpFlow(flow)
                expire.remove()
                connections.decrementAndGet()
            } else if (flow.selection.isValid) {
                if (flow.serverDataHeld && flow.machine.pending == null) {
                    transmitTcpHeldData(flow, loop.reply)
                }
                if (flow.sawRemoteEof && !flow.serverDataHeld) {
                    transmitTcpRemoteFin(flow, loop.reply, loop.noPayload, nowMillis)
                }
                maybeSendWindowUpdate(flow, nowNano, loop.reply, loop.noPayload)
                updateTcpInterest(flow)
            }
        }
    }

    private fun maybeSendWindowUpdate(
        flow: TcpFlowState,
        nowNano: Long,
        reply: ByteBuffer,
        noPayload: ByteBuffer,
    ) {
        val phaseReady = flow.machine.phase == TcpFlowMachine.Phase.ESTABLISHED ||
            flow.machine.phase == TcpFlowMachine.Phase.CLIENT_HALF_CLOSED
        val canUpdateWindow = flow.qos is FlowQosClass.Limited &&
            flow.acceptedClientBytes == 0 &&
            phaseReady
        if (!canUpdateWindow ||
            nowNano - flow.lastWindowUpdateNanos < WINDOW_UPDATE_INTERVAL_NANOS) {
            return
        }
        val newWindow = clientTcpWindow(flow)
        val threshold = minOf(flow.machine.localReceiveMss, maxOf(flow.advertisedWindow * 2, 1))
        val stalled = flow.advertisedWindow == 0 ||
            (flow.advertisedWindow < flow.machine.localReceiveMss && newWindow >= threshold)
        if (newWindow > flow.advertisedWindow && stalled) {
            sendTcpAck(flow, reply, noPayload)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        active.set(false)
        runCatching { selector?.wakeup() }
        val runner = thread
        if (runner != null && runner !== Thread.currentThread()) {
            try {
                runner.join(SHUTDOWN_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private companion object {
        const val IDLE_NANOS = 120_000_000_000L
        const val SELECT_MILLIS = 200L
        const val WINDOW_UPDATE_INTERVAL_NANOS = 200_000_000L
        const val SHUTDOWN_MILLIS = 1_500L
    }
}
