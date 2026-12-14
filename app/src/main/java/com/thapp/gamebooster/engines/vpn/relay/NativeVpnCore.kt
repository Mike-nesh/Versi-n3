package com.thapp.gamebooster.engines.vpn.relay

import java.nio.ByteBuffer

/** JNI façade for the optional Rust data plane. Every method has a Kotlin fallback path. */
object NativeVpnCore {
    @JvmField
    val isAvailable: Boolean = runCatching {
        System.loadLibrary("gb_vpn_core")
        true
    }.getOrDefault(false)

    @JvmStatic
    fun refusal(input: ByteBuffer, length: Int, output: ByteBuffer): Int =
        if (isAvailable) nativeRefusal(input, length, output) else 0

    @JvmStatic
    fun startTun(fd: Int, mtu: Int, callbacks: NativeTunCallbacks): Long =
        if (isAvailable) nativeStartTun(fd, mtu, callbacks) else 0L

    @JvmStatic
    fun stopTun(handle: Long) {
        if (isAvailable && handle != 0L) nativeStopTun(handle)
    }

    @JvmStatic
    fun qosConfigure(uid: Int, bytesPerSecond: Int): Boolean =
        isAvailable && nativeQosConfigure(uid, bytesPerSecond)

    @JvmStatic
    fun qosRemove(uid: Int) {
        if (isAvailable) nativeQosRemove(uid)
    }

    @JvmStatic
    fun qosClear() {
        if (isAvailable) nativeQosClear()
    }

    @JvmStatic
    fun qosHasLimit(uid: Int): Boolean = isAvailable && nativeQosHasLimit(uid)

    @JvmStatic
    fun qosAvailable(uid: Int, direction: Int): Int =
        if (isAvailable) nativeQosAvailable(uid, direction) else 0

    @JvmStatic
    fun qosReserve(uid: Int, direction: Int, wanted: Int): Int =
        if (isAvailable) nativeQosReserve(uid, direction, wanted) else 0

    @JvmStatic
    fun qosReserveDatagram(uid: Int, direction: Int, length: Int): Boolean =
        isAvailable && nativeQosReserveDatagram(uid, direction, length)

    @JvmStatic
    fun qosSettle(uid: Int, direction: Int, reserved: Int, actual: Int): Boolean =
        isAvailable && nativeQosSettle(uid, direction, reserved, actual)

    @JvmStatic
    fun qosCommitDatagram(uid: Int, direction: Int, bytes: Int): Boolean =
        isAvailable && nativeQosCommitDatagram(uid, direction, bytes)

    @JvmStatic
    fun qosRefundDatagram(uid: Int, direction: Int, bytes: Int) {
        if (isAvailable) nativeQosRefundDatagram(uid, direction, bytes)
    }

    @JvmStatic
    fun qosSuggestedWindow(uid: Int, maximum: Int): Int =
        if (isAvailable) nativeQosSuggestedWindow(uid, maximum) else 0

    @JvmStatic
    fun qosStats(): LongArray = if (isAvailable) nativeQosStats() else LongArray(4)

    @JvmStatic
    private external fun nativeRefusal(
        input: ByteBuffer,
        length: Int,
        output: ByteBuffer,
    ): Int

    @JvmStatic
    private external fun nativeStartTun(
        fd: Int,
        mtu: Int,
        callbacks: NativeTunCallbacks,
    ): Long

    @JvmStatic
    private external fun nativeStopTun(handle: Long)

    @JvmStatic
    private external fun nativeQosConfigure(uid: Int, rate: Int): Boolean

    @JvmStatic
    private external fun nativeQosRemove(uid: Int)

    @JvmStatic
    private external fun nativeQosClear()

    @JvmStatic
    private external fun nativeQosHasLimit(uid: Int): Boolean

    @JvmStatic
    private external fun nativeQosAvailable(uid: Int, direction: Int): Int

    @JvmStatic
    private external fun nativeQosReserve(uid: Int, direction: Int, wanted: Int): Int

    @JvmStatic
    private external fun nativeQosReserveDatagram(uid: Int, direction: Int, length: Int): Boolean

    @JvmStatic
    private external fun nativeQosSettle(uid: Int, direction: Int, reserved: Int, actual: Int): Boolean

    @JvmStatic
    private external fun nativeQosCommitDatagram(uid: Int, direction: Int, bytes: Int): Boolean

    @JvmStatic
    private external fun nativeQosRefundDatagram(uid: Int, direction: Int, bytes: Int)

    @JvmStatic
    private external fun nativeQosSuggestedWindow(uid: Int, maximum: Int): Int

    @JvmStatic
    private external fun nativeQosStats(): LongArray
}

/** Methods called synchronously by the native TUN reader thread. */
interface NativeTunCallbacks {
    fun onNativeTunReady(): Boolean
    fun onNativeTunPacket(buffer: ByteBuffer, length: Int): Boolean
    fun onNativeTunFailure(code: Int)
}
