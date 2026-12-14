package com.thapp.gamebooster.engines.vpn.relay

import com.thapp.gamebooster.core.net.FlowQosClass
import com.thapp.gamebooster.core.net.TcpFlowMachine
import com.thapp.gamebooster.core.net.UidBandwidthLimiter
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey

private const val LIMITED_WINDOW_MSS_MULTIPLIER = 4

internal fun ProtectedTcpRelay.enqueueTcpReply(reply: ByteBuffer, length: Int): Boolean =
    runCatching { offerTunReply(reply, length) }.getOrDefault(false)

internal fun ProtectedTcpRelay.clientTcpWindow(flow: TcpFlowState): Int {
    if (flow.acceptedClientBytes > 0) return 0
    val binding = flow.qos
    return if (binding is FlowQosClass.Limited) {
        limiter?.suggestedReceiveWindow(
            binding.uid,
            maxWindow = flow.machine.localReceiveMss * LIMITED_WINDOW_MSS_MULTIPLIER,
        ) ?: 0
    } else {
        flow.machine.localReceiveMss
    }
}

internal fun ProtectedTcpRelay.quotaTcpAvailable(
    flow: TcpFlowState,
    direction: UidBandwidthLimiter.Direction,
): Boolean {
    val binding = flow.qos
    return if (binding is FlowQosClass.Limited) {
        (limiter?.available(binding.uid, direction) ?: 0) > 0
    } else {
        true
    }
}

internal fun ProtectedTcpRelay.reserveTcpQuota(
    flow: TcpFlowState,
    direction: UidBandwidthLimiter.Direction,
    wanted: Int,
): Int = when (val binding = flow.qos) {
    FlowQosClass.Denied, FlowQosClass.Blocked -> 0
    FlowQosClass.Unmetered -> wanted
    is FlowQosClass.Limited -> limiter?.reserve(binding.uid, direction, wanted) ?: 0
}

internal fun ProtectedTcpRelay.refundTcpQuota(
    flow: TcpFlowState,
    direction: UidBandwidthLimiter.Direction,
    reserved: Int,
    actual: Int,
) {
    val binding = flow.qos
    if (binding is FlowQosClass.Limited &&
        limiter?.settle(binding.uid, direction, reserved, actual) != true) {
        throw IOException("TCP bandwidth policy was revoked.")
    }
}

internal fun ProtectedTcpRelay.updateTcpInterest(flow: TcpFlowState) {
    if (!flow.selection.isValid) return
    if (!flow.channel.isConnected) {
        flow.selection.interestOps(SelectionKey.OP_CONNECT)
        return
    }
    var ops = 0
    if (flow.acceptedClientBytes > 0 && quotaTcpAvailable(flow, UidBandwidthLimiter.Direction.UPLOAD)) {
        ops = ops or SelectionKey.OP_WRITE
    }
    if (canRequestRemoteRead(flow)) {
        ops = ops or SelectionKey.OP_READ
    }
    flow.selection.interestOps(ops)
}

internal fun ProtectedTcpRelay.recycleTcpSlot(slot: TcpSlot) {
    slot.length = 0
    slot.data.clear()
    free.offer(slot)
}

internal fun unlinkTcpFromPortIndex(
    flowsBySourcePort: MutableMap<Int, ArrayList<TcpFlowState>>,
    flow: TcpFlowState,
) {
    val bucket = flowsBySourcePort[flow.id.sourcePort] ?: return
    bucket.remove(flow)
    if (bucket.isEmpty()) flowsBySourcePort.remove(flow.id.sourcePort)
}

internal fun canReadRemoteTcp(flow: TcpFlowState): Boolean {
    val activePhase = flow.machine.phase == TcpFlowMachine.Phase.ESTABLISHED ||
        flow.machine.phase == TcpFlowMachine.Phase.CLIENT_HALF_CLOSED
    return flow.channel.isConnected &&
        flow.machine.pending == null &&
        !flow.serverDataHeld &&
        !flow.sawRemoteEof &&
        activePhase
}

private fun ProtectedTcpRelay.canRequestRemoteRead(flow: TcpFlowState): Boolean {
    val readablePhase = flow.machine.phase == TcpFlowMachine.Phase.ESTABLISHED ||
        flow.machine.phase == TcpFlowMachine.Phase.CLIENT_HALF_CLOSED
    val hasBufferWindow = !flow.serverDataHeld &&
        !flow.sawRemoteEof &&
        flow.machine.pending == null &&
        flow.machine.advertisedClientWindow > 0
    return hasBufferWindow &&
        readablePhase &&
        quotaTcpAvailable(flow, UidBandwidthLimiter.Direction.DOWNLOAD)
}
