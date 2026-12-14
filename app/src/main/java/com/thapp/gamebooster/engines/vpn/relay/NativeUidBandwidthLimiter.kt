package com.thapp.gamebooster.engines.vpn.relay

import com.thapp.gamebooster.core.net.UidBandwidthLimiter

/** Uses Rust's per-UID/per-direction bucket locks when the native library is packaged. */
internal class NativeUidBandwidthLimiter : UidBandwidthLimiter() {
    override fun configureUidBandwidthLimit(uid: Int, bytesPerSecond: Int): Boolean =
        NativeVpnCore.qosConfigure(uid, bytesPerSecond)

    override fun remove(uid: Int) = NativeVpnCore.qosRemove(uid)

    override fun clear() = NativeVpnCore.qosClear()

    override fun hasLimit(uid: Int): Boolean = NativeVpnCore.qosHasLimit(uid)

    override fun available(uid: Int, direction: UidBandwidthLimiter.Direction): Int =
        NativeVpnCore.qosAvailable(uid, direction.nativeValue)

    override fun reserve(uid: Int, direction: UidBandwidthLimiter.Direction, wanted: Int): Int =
        NativeVpnCore.qosReserve(uid, direction.nativeValue, wanted)

    override fun reserveDatagram(uid: Int, direction: UidBandwidthLimiter.Direction, length: Int): Boolean =
        NativeVpnCore.qosReserveDatagram(uid, direction.nativeValue, length)

    override fun settle(uid: Int, direction: UidBandwidthLimiter.Direction, reserved: Int, actual: Int): Boolean =
        NativeVpnCore.qosSettle(uid, direction.nativeValue, reserved, actual)

    override fun commitDatagram(uid: Int, direction: UidBandwidthLimiter.Direction, bytes: Int): Boolean =
        NativeVpnCore.qosCommitDatagram(uid, direction.nativeValue, bytes)

    override fun refundDatagram(uid: Int, direction: UidBandwidthLimiter.Direction, bytes: Int) =
        NativeVpnCore.qosRefundDatagram(uid, direction.nativeValue, bytes)

    override fun suggestedReceiveWindow(uid: Int, maxWindow: Int): Int =
        NativeVpnCore.qosSuggestedWindow(uid, maxWindow)

    override fun readBandwidthLimiterStats(): UidBandwidthLimiter.Snapshot {
        val values = NativeVpnCore.qosStats()
        return UidBandwidthLimiter.Snapshot(
            configuredUids = values.getOrElse(0) { 0L }.toInt(),
            uploadBytes = values.getOrElse(1) { 0L },
            downloadBytes = values.getOrElse(2) { 0L },
            deniedReservations = values.getOrElse(3) { 0L },
        )
    }

    private val UidBandwidthLimiter.Direction.nativeValue: Int
        get() = when (this) {
            UidBandwidthLimiter.Direction.UPLOAD -> 0
            UidBandwidthLimiter.Direction.DOWNLOAD -> 1
        }

    companion object {
        fun createOrFallback(): UidBandwidthLimiter =
            if (NativeVpnCore.isAvailable) NativeUidBandwidthLimiter() else UidBandwidthLimiter()
    }
}
