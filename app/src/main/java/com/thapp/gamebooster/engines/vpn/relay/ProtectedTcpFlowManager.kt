package com.thapp.gamebooster.engines.vpn.relay

import com.thapp.gamebooster.core.net.FlowDscpPolicy
import com.thapp.gamebooster.core.net.FlowQosClass
import com.thapp.gamebooster.core.net.TcpFlowMachine
import com.thapp.gamebooster.core.net.TcpPacketCodec
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.security.SecureRandom

internal class TcpSlot(size: Int) {
    val data: ByteBuffer = ByteBuffer.allocateDirect(size)
    var length = 0
}

@Suppress("LongParameterList")
internal class TcpFlowState(
    val id: TcpPacketCodec.FlowKey,
    val channel: SocketChannel,
    val selection: SelectionKey,
    val machine: TcpFlowMachine,
    val qos: FlowQosClass,
    val toRemote: ByteBuffer,
    val fromRemote: ByteBuffer,
    var lastActivityNanos: Long,
) {
    var acceptedClientBytes = 0
    var serverDataHeld = false
    var sawRemoteEof = false
    var advertisedWindow = MAX_TCP_RECEIVE_WINDOW
    var lastWindowUpdateNanos = 0L
}

internal class TcpLoopState(
    val selector: Selector,
    val mtu: Int,
) {
    val flows = LinkedHashMap<TcpPacketCodec.FlowKey, TcpFlowState>(TCP_MAX_FLOWS)
    val flowsBySourcePort = HashMap<Int, ArrayList<TcpFlowState>>(TCP_MAX_FLOWS)
    val view = TcpPacketCodec.View()
    val reply: ByteBuffer = ByteBuffer.allocateDirect(mtu)
    val noPayload: ByteBuffer = ByteBuffer.allocateDirect(0)
    val random = SecureRandom()
}

internal const val MIN_IPV6_MTU = 1_280
internal const val MAX_TCP_RECEIVE_WINDOW = 65_535
internal const val MIN_IPV4_TCP_PACKET_BYTES = 40
internal const val MIN_IPV6_TCP_PACKET_BYTES = 60
internal const val IPV4_VERSION = 4
internal const val IPV4_HEADER_BYTES = 20
internal const val IPV6_HEADER_BYTES = 40
internal const val TCP_HEADER_BYTES = 20
internal const val MIN_TCP_MSS_BYTES = 536
internal const val DEFAULT_TCP_MSS_BYTES = 1_460
internal const val TCP_SOCKET_BUFFER_BYTES = 64 * 1_024
internal const val NANOS_PER_MILLISECOND = 1_000_000L
internal const val TCP_MAX_FLOWS = 256
internal const val TCP_QUEUE_DEPTH = 256
internal const val PORT_BUCKET_INITIAL_CAPACITY = 2
internal val TCP_EMPTY_PAYLOAD: ByteBuffer = ByteBuffer.allocateDirect(0).asReadOnlyBuffer()

internal fun ProtectedTcpRelay.drainTcpIncoming(loop: TcpLoopState) {
    repeat(TCP_QUEUE_DEPTH) {
        val slot = waiting.poll() ?: return
        var currentFlow: TcpFlowState? = null
        try {
            if (!isTcpRelayReady()) return@repeat
            slot.data.position(0)
            slot.data.limit(slot.length)
            if (!loop.view.parse(slot.data, slot.length)) {
                dropped.incrementAndGet()
                return@repeat
            }
            val existing = findTcpFlow(loop.flowsBySourcePort, loop.view)
            currentFlow = existing
            if (existing == null) {
                handleNewTcpFlow(loop)
            } else if (!runCatching { permitFlow(existing.id) }.getOrDefault(false)) {
                removeTcpFlow(loop.flows, loop.flowsBySourcePort, existing)
                blocked.incrementAndGet()
            } else {
                handleExistingTcpFlow(loop, existing, slot)
            }
        } catch (_: IOException) {
            currentFlow?.let { removeTcpFlow(loop.flows, loop.flowsBySourcePort, it) }
            dropped.incrementAndGet()
        } catch (_: RuntimeException) {
            currentFlow?.let { removeTcpFlow(loop.flows, loop.flowsBySourcePort, it) }
            dropped.incrementAndGet()
        } finally {
            recycleTcpSlot(slot)
        }
    }
}

private fun ProtectedTcpRelay.handleNewTcpFlow(loop: TcpLoopState) {
    val view = loop.view
    val flowId = TcpPacketCodec.keyOf(view)
    val isPlainSyn = (view.flags and TcpPacketCodec.SYN) != 0 &&
        (view.flags and (TcpPacketCodec.ACK or TcpPacketCodec.FIN or TcpPacketCodec.RST)) == 0 &&
        view.payloadLength == 0
    when {
        !isPlainSyn -> {
            sendOrphanTcpReset(flowId, view, loop.reply, loop.noPayload)
            blocked.incrementAndGet()
        }
        !runCatching { permitFlow(flowId) }.getOrDefault(false) -> blocked.incrementAndGet()
        loop.flows.size >= TCP_MAX_FLOWS -> {
            sendTcpConnectRefusal(flowId, TcpPacketCodec.increment(view.seq, 1), loop.reply)
            dropped.incrementAndGet()
        }
        else -> createTcpFlow(loop, flowId)
    }
}

private fun ProtectedTcpRelay.handleExistingTcpFlow(
    loop: TcpLoopState,
    existing: TcpFlowState,
    slot: TcpSlot,
) {
    existing.lastActivityNanos = System.nanoTime()
    val oldPending = existing.machine.pending
    val action = existing.machine.onAppPacket(loop.view)
    if (oldPending?.kind == TcpFlowMachine.PendingKind.PAYLOAD &&
        existing.machine.pending == null &&
        existing.serverDataHeld) {
        existing.serverDataHeld = false
        existing.fromRemote.clear()
    }
    val closedByAction = applyExistingTcpAction(loop, existing, slot, action)
    if (closedByAction) return
    if (existing.machine.canRetire()) {
        removeTcpFlow(loop.flows, loop.flowsBySourcePort, existing)
    } else if (existing.selection.isValid) {
        updateTcpInterest(existing)
    }
}

private fun ProtectedTcpRelay.applyExistingTcpAction(
    loop: TcpLoopState,
    existing: TcpFlowState,
    slot: TcpSlot,
    action: TcpFlowMachine.AppAction,
): Boolean {
    var closedByAction = false
    when (action) {
        TcpFlowMachine.AppAction.IGNORE -> Unit
        TcpFlowMachine.AppAction.CLOSE -> {
            removeTcpFlow(loop.flows, loop.flowsBySourcePort, existing)
            closedByAction = true
        }
        TcpFlowMachine.AppAction.REPLAY_HANDSHAKE -> sendTcpPending(existing, loop.reply, loop.noPayload)
        TcpFlowMachine.AppAction.SEND_ACK -> sendTcpAck(existing, loop.reply, loop.noPayload)
        TcpFlowMachine.AppAction.SHUTDOWN_REMOTE_OUTPUT -> {
            runCatching { existing.channel.socket().shutdownOutput() }
            sendTcpAck(existing, loop.reply, loop.noPayload)
        }
        TcpFlowMachine.AppAction.FORWARD_DATA -> {
            if (loop.view.payloadLength > existing.toRemote.capacity()) {
                removeTcpFlow(loop.flows, loop.flowsBySourcePort, existing)
                dropped.incrementAndGet()
                closedByAction = true
            } else {
                existing.toRemote.clear()
                val src = slot.data.duplicate()
                src.position(loop.view.payloadOffset)
                src.limit(loop.view.payloadOffset + loop.view.payloadLength)
                existing.toRemote.put(src)
                existing.toRemote.flip()
                existing.acceptedClientBytes = loop.view.payloadLength
                writeTcpToRemote(existing, loop.reply, loop.noPayload)
            }
        }
    }
    return closedByAction
}

private fun findTcpFlow(
    flowsBySourcePort: Map<Int, ArrayList<TcpFlowState>>,
    packet: TcpPacketCodec.View,
): TcpFlowState? {
    val bucket = flowsBySourcePort[packet.sourcePort] ?: return null
    for (i in 0 until bucket.size) {
        val flow = bucket[i]
        val k = flow.id
        val matchedAddress = k.version == packet.version &&
            k.sourceHigh == packet.sourceHigh &&
            k.sourceLow == packet.sourceLow &&
            k.destinationHigh == packet.destinationHigh &&
            k.destinationLow == packet.destinationLow
        if (matchedAddress &&
            k.sourcePort == packet.sourcePort &&
            k.destinationPort == packet.destinationPort) {
            return flow
        }
    }
    return null
}

private fun ProtectedTcpRelay.createTcpFlow(
    loop: TcpLoopState,
    id: TcpPacketCodec.FlowKey,
) {
    var channel: SocketChannel? = null
    var insertedFlow: TcpFlowState? = null
    var machine: TcpFlowMachine? = null
    try {
        val (openChannel, classification) = openAuthorizedTcpChannel(id) ?: return
        channel = openChannel
        val ipSize = if (id.version == IPV4_VERSION) IPV4_HEADER_BYTES else IPV6_HEADER_BYTES
        val localReceiveMss = (mtu - ipSize - TCP_HEADER_BYTES).coerceIn(MIN_TCP_MSS_BYTES, DEFAULT_TCP_MSS_BYTES)
        val requestedMss = loop.view.mss.takeIf { it >= MIN_TCP_MSS_BYTES } ?: DEFAULT_TCP_MSS_BYTES
        val clientMss = minOf(requestedMss, localReceiveMss)
        val flowMachine = TcpFlowMachine(
            clientInitialSeq = loop.view.seq,
            serverInitialSeq = TcpPacketCodec.maskSequenceNumber(loop.random.nextInt().toLong()),
            clientMss = clientMss,
            localReceiveMss = localReceiveMss,
        )
        machine = flowMachine
        val connected = openChannel.connect(InetSocketAddress(id.remoteAddress(), id.destinationPort))
        val registration = openChannel.register(
            loop.selector,
            if (connected) SelectionKey.OP_READ else SelectionKey.OP_CONNECT,
        )
        val flow = TcpFlowState(
            id, openChannel, registration, flowMachine, classification,
            ByteBuffer.allocateDirect(mtu), ByteBuffer.allocateDirect(mtu), System.nanoTime(),
        )
        registration.attach(flow)
        loop.flows[id] = flow
        loop.flowsBySourcePort.getOrPut(flow.id.sourcePort) { ArrayList(PORT_BUCKET_INITIAL_CAPACITY) }.add(flow)
        insertedFlow = flow
        connections.incrementAndGet()
        opened.incrementAndGet()
        if (connected) finishTcpConnect(flow, syncConnectReply, TCP_EMPTY_PAYLOAD)
    } catch (_: IOException) {
        cleanupFailedTcpCreate(loop, insertedFlow, channel)
        machine?.let { sendTcpConnectRefusal(id, it.clientNext, syncConnectReply) }
    } catch (_: RuntimeException) {
        cleanupFailedTcpCreate(loop, insertedFlow, channel)
    }
}

private fun ProtectedTcpRelay.openAuthorizedTcpChannel(
    id: TcpPacketCodec.FlowKey,
): Pair<SocketChannel, FlowQosClass>? {
    val openChannel = SocketChannel.open()
    return try {
        val socket = openChannel.socket()
        socket.bind(InetSocketAddress(0))
        openChannel.configureBlocking(false)
        val classification = runCatching { classifyQos(id) }.getOrDefault(FlowQosClass.Denied)
        val qosAllowed = classification == FlowQosClass.Unmetered ||
            (classification is FlowQosClass.Limited && limiter?.hasLimit(classification.uid) == true)
        val protectedOk = if (qosAllowed) protectSocket(socket) else false
        if (!qosAllowed || !protectedOk) {
            if (qosAllowed) failedProtection.incrementAndGet() else blocked.incrementAndGet()
            openChannel.close()
            null
        } else {
            runCatching { socket.tcpNoDelay = true }
            runCatching { socket.sendBufferSize = TCP_SOCKET_BUFFER_BYTES }
            runCatching { socket.receiveBufferSize = TCP_SOCKET_BUFFER_BYTES }
            FlowDscpPolicy.socketHint(classification, allowDscpHints)?.let { hint ->
                runCatching { socket.trafficClass = hint }
            }
            openChannel to classification
        }
    } catch (_: IOException) {
        runCatching { openChannel.close() }
        null
    } catch (_: RuntimeException) {
        runCatching { openChannel.close() }
        null
    }
}

private fun ProtectedTcpRelay.cleanupFailedTcpCreate(
    loop: TcpLoopState,
    insertedFlow: TcpFlowState?,
    channel: SocketChannel?,
) {
    if (insertedFlow != null) {
        removeTcpFlow(loop.flows, loop.flowsBySourcePort, insertedFlow)
    } else {
        runCatching { channel?.close() }
    }
    dropped.incrementAndGet()
}

internal fun ProtectedTcpRelay.removeTcpFlow(
    flows: MutableMap<TcpPacketCodec.FlowKey, TcpFlowState>,
    flowsBySourcePort: MutableMap<Int, ArrayList<TcpFlowState>>,
    flow: TcpFlowState,
) {
    if (flows.remove(flow.id) != null) {
        unlinkTcpFromPortIndex(flowsBySourcePort, flow)
        connections.decrementAndGet()
    }
    closeTcpFlow(flow)
}

internal fun closeTcpFlow(flow: TcpFlowState) {
    flow.machine.close()
    runCatching { flow.selection.cancel() }
    runCatching { flow.channel.close() }
}
