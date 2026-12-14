package com.thapp.gamebooster.engines.vpn.relay

import com.thapp.gamebooster.core.net.FlowQosClass
import com.thapp.gamebooster.core.net.UdpPacketCodec
import com.thapp.gamebooster.core.net.UidBandwidthLimiter
import com.thapp.gamebooster.engines.vpn.dns.DnsPacketGateway
import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@Suppress("LongParameterList")
class ProtectedUdpRelay(
    internal val protectSocket: (DatagramSocket) -> Boolean,
    internal val transportReady: () -> Boolean = { false },
    internal val permitFlow: (UdpPacketCodec.FlowKey) -> Boolean = { false },
    internal val classifyQos: (UdpPacketCodec.FlowKey) -> FlowQosClass = { FlowQosClass.Denied },
    internal val limiter: UidBandwidthLimiter? = null,
    internal val offerTunReply: (ByteBuffer, Int) -> Boolean = { _, _ -> false },
    internal val dnsGateway: DnsPacketGateway? = null,
    internal val mtu: Int = UdpPacketCodec.MAX_PACKET_BYTES,
    internal val allowDscpHints: Boolean = false,
    internal val resolveOwnerUid: (UdpPacketCodec.FlowKey) -> Int? = { null },
) : Closeable {
    init { require(mtu in MIN_IPV6_MTU..UdpPacketCodec.MAX_PACKET_BYTES) }

    data class Snapshot(
        val running: Boolean,
        val activeFlows: Int,
        val forwardedDatagrams: Long,
        val receivedDatagrams: Long,
        val deniedDatagrams: Long,
        val droppedDatagrams: Long,
        val failedProtection: Long,
    )

    internal val running = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    internal val newPackets = ArrayBlockingQueue<UdpSlot>(UDP_QUEUE_CAPACITY)
    internal val freeSlots = ArrayBlockingQueue<UdpSlot>(UDP_QUEUE_CAPACITY)
    internal val outboundCount = AtomicLong()
    internal val inboundCount = AtomicLong()
    internal val deniedCount = AtomicLong()
    internal val droppedCount = AtomicLong()
    internal val protectFailedCount = AtomicLong()
    internal val flowCount = AtomicInteger()

    @Volatile private var selector: Selector? = null
    @Volatile private var worker: Thread? = null

    init {
        repeat(UDP_QUEUE_CAPACITY) {
            check(freeSlots.offer(UdpSlot(mtu)))
        }
    }

    @Synchronized
    fun start(): Boolean {
        if (closed.get()) return false
        if (running.get()) return true
        if (!runCatching { transportReady() }.getOrDefault(false)) return false
        val opened = try {
            Selector.open()
        } catch (_: IOException) {
            return false
        }
        selector = opened
        running.set(true)
        worker = Thread({ eventLoop(opened) }, "gb-vpn-udp-selector").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun offerTunPacket(packet: ByteBuffer, length: Int): Boolean {
        val acceptsPacket = running.get() && !closed.get() &&
            length in MIN_UDP_PACKET_BYTES..mtu && length <= packet.limit()
        if (!acceptsPacket) return false
        val slot = freeSlots.poll() ?: run {
            droppedCount.incrementAndGet()
            return false
        }
        slot.length = length
        slot.bytes.clear()
        val src = packet.duplicate()
        src.position(0)
        src.limit(length)
        slot.bytes.put(src)
        if (!running.get() || closed.get() || !newPackets.offer(slot)) {
            recycleUdpSlot(slot)
            droppedCount.incrementAndGet()
            return false
        }
        if (closed.get() || !running.get()) {
            if (newPackets.remove(slot)) recycleUdpSlot(slot)
            droppedCount.incrementAndGet()
            return false
        }
        runCatching { selector?.wakeup() }
        return true
    }

    fun readUdpRelayStats(): Snapshot = Snapshot(
        running = running.get(),
        activeFlows = flowCount.get(),
        forwardedDatagrams = outboundCount.get(),
        receivedDatagrams = inboundCount.get(),
        deniedDatagrams = deniedCount.get(),
        droppedDatagrams = droppedCount.get(),
        failedProtection = protectFailedCount.get(),
    )

    private fun eventLoop(opened: Selector) {
        val flows = LinkedHashMap<UdpPacketCodec.FlowKey, UdpFlowState>(
            UDP_MAX_FLOWS, FLOW_MAP_LOAD_FACTOR, true,
        )
        val loop = UdpLoopBuffers(opened, flows, mtu)
        var lastExpiryNanos = System.nanoTime()
        try {
            while (running.get()) {
                if (!runCatching { transportReady() }.getOrDefault(false)) break
                opened.select(SELECT_INTERVAL_MILLIS)
                if (!running.get() || !runCatching { transportReady() }.getOrDefault(false)) break
                drainUdpQueue(loop)
                if (!running.get()) break
                processSelectedKeys(loop)
                for (flow in flows.values) {
                    if (flow.selectionKey.isValid) updateUdpInterest(flow)
                }
                val now = System.nanoTime()
                if (now - lastExpiryNanos >= EXPIRE_INTERVAL_NANOS) {
                    expireIdleFlows(flows, now)
                    lastExpiryNanos = now
                }
            }
        } catch (_: IOException) {
            droppedCount.incrementAndGet()
        } catch (_: RuntimeException) {
            droppedCount.incrementAndGet()
        } finally {
            running.set(false)
            flows.values.forEach(::closeUdpFlow)
            flows.clear()
            flowCount.set(0)
            while (true) {
                val slot = newPackets.poll() ?: break
                recycleUdpSlot(slot)
            }
            runCatching { opened.close() }
            selector = null
        }
    }

    private fun processSelectedKeys(loop: UdpLoopBuffers) {
        val selected = loop.opened.selectedKeys().iterator()
        while (selected.hasNext()) {
            val key = selected.next()
            selected.remove()
            if (!key.isValid) continue
            val flow = key.attachment() as? UdpFlowState ?: continue
            processSingleUdpKey(key, flow, loop)
        }
    }

    private fun processSingleUdpKey(
        key: SelectionKey,
        flow: UdpFlowState,
        loop: UdpLoopBuffers,
    ) {
        try {
            if (!runCatching { transportReady() && permitFlow(flow.key) }.getOrDefault(false)) {
                deniedCount.incrementAndGet()
                removeUdpFlow(loop.flows, flow)
            } else {
                if (key.isWritable) flushUdpPending(flow)
                if (key.isValid && key.isReadable) readUdpReplies(flow, loop)
                if (key.isValid) updateUdpInterest(flow)
            }
        } catch (_: IOException) {
            droppedCount.incrementAndGet()
            removeUdpFlow(loop.flows, flow)
        } catch (_: RuntimeException) {
            droppedCount.incrementAndGet()
            removeUdpFlow(loop.flows, flow)
        }
    }

    private fun expireIdleFlows(
        flows: MutableMap<UdpPacketCodec.FlowKey, UdpFlowState>,
        now: Long,
    ) {
        val iterator = flows.values.iterator()
        while (iterator.hasNext()) {
            val flow = iterator.next()
            if (now - flow.lastUsedNanos >= IDLE_NANOS) {
                closeUdpFlow(flow)
                iterator.remove()
                flowCount.decrementAndGet()
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        running.set(false)
        runCatching { selector?.wakeup() }
        val currentWorker = worker
        if (currentWorker != null && currentWorker !== Thread.currentThread()) {
            try {
                currentWorker.join(SHUTDOWN_WAIT_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private companion object {
        const val MIN_IPV6_MTU = 1_280
        const val FLOW_MAP_LOAD_FACTOR = 0.75f
        const val SELECT_INTERVAL_MILLIS = 200L
        const val SHUTDOWN_WAIT_MILLIS = 1_500L
        const val IDLE_NANOS = 90_000_000_000L
        const val EXPIRE_INTERVAL_NANOS = 1_000_000_000L
    }
}
