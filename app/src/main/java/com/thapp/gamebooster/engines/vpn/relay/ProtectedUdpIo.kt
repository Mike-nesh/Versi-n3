package com.thapp.gamebooster.engines.vpn.relay

import com.thapp.gamebooster.core.net.DnsWireCodec
import com.thapp.gamebooster.core.net.FlowDscpPolicy
import com.thapp.gamebooster.core.net.FlowQosClass
import com.thapp.gamebooster.core.net.UdpPacketCodec
import com.thapp.gamebooster.core.net.UidBandwidthLimiter
import com.thapp.gamebooster.engines.vpn.dns.DnsPacketGateway
import java.io.IOException
import java.net.InetSocketAddress
import java.net.StandardProtocolFamily
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector

internal class UdpSlot(capacity: Int) {
    val bytes: ByteBuffer = ByteBuffer.allocateDirect(capacity)
    var length: Int = 0
}

internal class UdpFlowState(
    val key: UdpPacketCodec.FlowKey,
    val channel: DatagramChannel,
    val selectionKey: SelectionKey,
    val qos: FlowQosClass,
    val ownerUid: Int,
    var lastUsedNanos: Long,
) {
    var pending: UdpSlot? = null
    var reservedPendingBytes = 0
    val outstandingDns = DnsOutstandingTracker()
}

internal class UdpLoopBuffers(
    val opened: Selector,
    val flows: MutableMap<UdpPacketCodec.FlowKey, UdpFlowState>,
    val mtu: Int,
) {
    val view = UdpPacketCodec.View()
    val lookup = UdpPacketCodec.FlowKey()
    val recv: ByteBuffer = ByteBuffer.allocateDirect(mtu + 1)
    val reply: ByteBuffer = ByteBuffer.allocateDirect(mtu)
    val dnsPayload: ByteBuffer = ByteBuffer.allocateDirect(DnsWireCodec.MAX_MESSAGE_BYTES)
}

private data class DnsOutboundDecision(
    val consumed: Boolean,
    val question: DnsWireCodec.Question? = null,
)

internal const val UDP_IPV4_VERSION = 4
internal const val MIN_UDP_PACKET_BYTES = 28
internal const val UDP_DNS_PORT = 53
internal const val UDP_QUEUE_CAPACITY = 256
internal const val UDP_MAX_FLOWS = 512
internal const val UDP_SOCKET_BUFFER_BYTES = 128 * 1024
internal const val UDP_MAX_READS_PER_TICK = 16
internal const val MIN_UDP_READ_CREDIT = 64

internal fun ProtectedUdpRelay.drainUdpQueue(loop: UdpLoopBuffers) {
    repeat(UDP_QUEUE_CAPACITY) {
        val slot = newPackets.poll() ?: return
        var retained = false
        try {
            retained = processQueuedUdpSlot(loop, slot)
        } catch (_: IOException) {
            droppedCount.incrementAndGet()
            loop.flows[loop.lookup]?.let { removeUdpFlow(loop.flows, it) }
        } catch (_: RuntimeException) {
            droppedCount.incrementAndGet()
            loop.flows[loop.lookup]?.let { removeUdpFlow(loop.flows, it) }
        } finally {
            if (!retained) recycleUdpSlot(slot)
        }
    }
}

private fun ProtectedUdpRelay.processQueuedUdpSlot(loop: UdpLoopBuffers, slot: UdpSlot): Boolean {
    slot.bytes.position(0)
    slot.bytes.limit(slot.length)
    var retained = false
    var dropIncrement = 1
    if (loop.view.parse(slot.bytes, slot.length)) {
        loop.lookup.from(loop.view)
        val permitted = runCatching {
            running.get() && transportReady() && permitFlow(loop.lookup)
        }.getOrDefault(false)
        if (!permitted) {
            deniedCount.incrementAndGet()
            dropIncrement = 0
        } else {
            val (forwardedRetained, droppedNow) = forwardPermittedUdpSlot(loop, slot)
            retained = forwardedRetained
            dropIncrement = droppedNow
        }
    }
    if (dropIncrement > 0) droppedCount.incrementAndGet()
    return retained
}

private fun ProtectedUdpRelay.forwardPermittedUdpSlot(loop: UdpLoopBuffers, slot: UdpSlot): Pair<Boolean, Int> {
    val existingFlow = loop.flows[loop.lookup]
    val ownerUid = existingFlow?.ownerUid
        ?: (runCatching { resolveOwnerUid(loop.lookup) }.getOrNull() ?: 0)
    val dnsDecision = handleOutboundDns(loop, slot.bytes, ownerUid)
    if (dnsDecision.consumed) return false to 0
    val dnsQuestion = dnsDecision.question
    val flow = existingFlow ?: createUdpFlow(loop.opened, loop.flows, loop.lookup, ownerUid)
    val ready = flow != null &&
        loop.view.payloadLength > 0 &&
        flow.pending == null &&
        (dnsQuestion == null || flow.outstandingDns.canRegister(dnsQuestion))
    return if (flow != null && ready) {
        dispatchOutboundDatagram(flow, loop.flows, slot, loop.view, dnsQuestion) to 0
    } else {
        false to 1
    }
}

private fun ProtectedUdpRelay.handleOutboundDns(
    loop: UdpLoopBuffers,
    packet: ByteBuffer,
    ownerUid: Int,
): DnsOutboundDecision {
    val result = when {
        loop.lookup.destinationPort != UDP_DNS_PORT -> DnsOutboundDecision(consumed = false)
        dnsGateway == null -> {
            deniedCount.incrementAndGet()
            DnsOutboundDecision(consumed = true)
        }
        loop.view.payloadLength > DnsWireCodec.MAX_PASSTHROUGH_MESSAGE_BYTES -> {
            droppedCount.incrementAndGet()
            DnsOutboundDecision(consumed = true)
        }
        else -> queryDnsGateway(loop, packet, ownerUid)
    }
    return result
}

private fun ProtectedUdpRelay.queryDnsGateway(
    loop: UdpLoopBuffers,
    packet: ByteBuffer,
    ownerUid: Int,
): DnsOutboundDecision {
    val gateway = dnsGateway ?: return DnsOutboundDecision(consumed = true)
    return when (val result = gateway.query(
        loop.lookup, packet, loop.view.payloadOffset, loop.view.payloadLength, loop.dnsPayload, ownerUid = ownerUid,
    )) {
        is DnsPacketGateway.QueryDecision.LocalReply -> {
            val encoded = UdpPacketCodec.encodeReply(loop.lookup, loop.dnsPayload, loop.reply, mtu)
            if (encoded > 0 && runCatching { offerTunReply(loop.reply, encoded) }.getOrDefault(false)) {
                inboundCount.incrementAndGet()
            } else {
                droppedCount.incrementAndGet()
            }
            DnsOutboundDecision(consumed = true)
        }
        is DnsPacketGateway.QueryDecision.Forward ->
            DnsOutboundDecision(consumed = false, question = result.question)
        DnsPacketGateway.QueryDecision.Reject -> {
            droppedCount.incrementAndGet()
            DnsOutboundDecision(consumed = true)
        }
    }
}

private fun ProtectedUdpRelay.dispatchOutboundDatagram(
    flow: UdpFlowState,
    flows: MutableMap<UdpPacketCodec.FlowKey, UdpFlowState>,
    slot: UdpSlot,
    view: UdpPacketCodec.View,
    dnsQuestion: DnsWireCodec.Question?,
): Boolean {
    val billedUid = (flow.qos as? FlowQosClass.Limited)?.uid
    val reservedOk = billedUid == null ||
        limiter?.reserveDatagram(billedUid, UidBandwidthLimiter.Direction.UPLOAD, view.payloadLength) == true
    var retained = false
    if (!reservedOk) {
        droppedCount.incrementAndGet()
    } else if (dnsQuestion != null && !flow.outstandingDns.register(dnsQuestion)) {
        refundUdpUpload(billedUid, view.payloadLength)
        droppedCount.incrementAndGet()
    } else {
        flow.lastUsedNanos = System.nanoTime()
        slot.bytes.position(view.payloadOffset)
        slot.bytes.limit(view.payloadOffset + view.payloadLength)
        val sent = try {
            flow.channel.write(slot.bytes)
        } catch (error: IOException) {
            if (dnsQuestion != null) flow.outstandingDns.completeDnsQuestion(dnsQuestion)
            refundUdpUpload(billedUid, view.payloadLength)
            throw error
        }
        if (sent == view.payloadLength) {
            if (billedUid != null) limiter?.commitDatagram(billedUid, UidBandwidthLimiter.Direction.UPLOAD, sent)
            outboundCount.incrementAndGet()
        } else if (sent == 0 && view.payloadLength > 0) {
            flow.pending = slot
            flow.reservedPendingBytes = view.payloadLength
            flow.selectionKey.interestOps(SelectionKey.OP_READ or SelectionKey.OP_WRITE)
            retained = true
        } else {
            if (dnsQuestion != null) flow.outstandingDns.completeDnsQuestion(dnsQuestion)
            refundUdpUpload(billedUid, view.payloadLength)
            droppedCount.incrementAndGet()
            removeUdpFlow(flows, flow)
        }
    }
    return retained
}

private fun ProtectedUdpRelay.refundUdpUpload(billedUid: Int?, length: Int) {
    if (billedUid != null) {
        limiter?.refundDatagram(billedUid, UidBandwidthLimiter.Direction.UPLOAD, length)
    }
}

private fun ProtectedUdpRelay.createUdpFlow(
    opened: Selector,
    flows: MutableMap<UdpPacketCodec.FlowKey, UdpFlowState>,
    lookup: UdpPacketCodec.FlowKey,
    resolvedUid: Int,
): UdpFlowState? {
    if (flows.size >= UDP_MAX_FLOWS) {
        flows.values.firstOrNull()?.let { removeUdpFlow(flows, it) }
    }
    val frozen = lookup.frozen()
    var channel: DatagramChannel? = null
    return try {
        val openedChannel = DatagramChannel.open(
            if (frozen.version == UDP_IPV4_VERSION) StandardProtocolFamily.INET else StandardProtocolFamily.INET6,
        )
        channel = openedChannel
        configureAndRegisterUdpChannel(opened, flows, openedChannel, frozen, resolvedUid)
    } catch (_: IOException) {
        runCatching { channel?.close() }
        null
    } catch (_: RuntimeException) {
        runCatching { channel?.close() }
        null
    }
}

private fun ProtectedUdpRelay.configureAndRegisterUdpChannel(
    opened: Selector,
    flows: MutableMap<UdpPacketCodec.FlowKey, UdpFlowState>,
    openedChannel: DatagramChannel,
    frozen: UdpPacketCodec.FlowKey,
    resolvedUid: Int,
): UdpFlowState? {
    val socket = openedChannel.socket()
    socket.bind(InetSocketAddress(0))
    openedChannel.configureBlocking(false)
    val classification = runCatching { classifyQos(frozen) }.getOrDefault(FlowQosClass.Denied)
    val allowed = classification == FlowQosClass.Unmetered ||
        (classification is FlowQosClass.Limited && limiter?.hasLimit(classification.uid) == true)
    if (!allowed || !protectSocket(socket)) {
        if (allowed) protectFailedCount.incrementAndGet()
        openedChannel.close()
        return null
    }
    runCatching { socket.sendBufferSize = UDP_SOCKET_BUFFER_BYTES }
    runCatching { socket.receiveBufferSize = UDP_SOCKET_BUFFER_BYTES }
    FlowDscpPolicy.socketHint(classification, allowDscpHints)?.let { hint ->
        runCatching { socket.trafficClass = hint }
    }
    openedChannel.connect(InetSocketAddress(frozen.remoteAddress(), frozen.destinationPort))
    val registration = openedChannel.register(opened, SelectionKey.OP_READ)
    val effectiveUid = (classification as? FlowQosClass.Limited)?.uid ?: resolvedUid
    val flow = UdpFlowState(
        frozen, openedChannel, registration, classification, effectiveUid, System.nanoTime(),
    )
    registration.attach(flow)
    flows[frozen] = flow
    flowCount.incrementAndGet()
    return flow
}

internal fun ProtectedUdpRelay.recycleUdpSlot(slot: UdpSlot) {
    slot.length = 0
    slot.bytes.clear()
    check(freeSlots.offer(slot)) { "UDP buffer ownership corrupted." }
}
