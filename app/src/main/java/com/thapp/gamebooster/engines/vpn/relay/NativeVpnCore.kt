package com.thapp.gamebooster.engines.vpn.relay

import java.net.InetAddress

interface NativeVpnHostBridge {
    fun onNativeProtectSocket(fd: Int): Boolean
    fun onNativeResolveOwnerUid(
        protocol: Int,
        srcIp: ByteArray,
        srcPort: Int,
        dstIp: ByteArray,
        dstPort: Int,
    ): Int
    fun onNativeEngineFailure(errorCode: Int)
}

data class NativeVpnMetrics(
    val tunPackets: Long = 0L,
    val tunBytes: Long = 0L,
    val ipv4Packets: Long = 0L,
    val ipv6Packets: Long = 0L,
    val droppedPackets: Long = 0L,
    val refusedPackets: Long = 0L,
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val deniedReservations: Long = 0L,
    val activeTcpFlows: Int = 0,
    val activeUdpFlows: Int = 0,
    val dnsCacheHits: Long = 0L,
    val dnsBlockedDomains: Long = 0L,
    val limitedUidCount: Int = 0,
    val pmtuTooBigSent: Long = 0L,
)

object NativeVpnCore {
    const val MODE_BLOCK_ONLY = 0
    const val MODE_HYBRID = 1

    const val POLICY_BYPASS: Byte = 0
    const val POLICY_ALLOW: Byte = 1
    const val POLICY_THROTTLE: Byte = 2
    const val POLICY_BLOCK: Byte = 3

    const val METRICS_FIELD_COUNT = 15

    private val metricsScratch = ThreadLocal.withInitial { LongArray(METRICS_FIELD_COUNT) }

    @JvmField
    val isAvailable: Boolean = runCatching {
        System.loadLibrary("gb_vpn_core")
        true
    }.getOrDefault(false)

    fun startEngine(
        sourceFd: Int,
        mode: Int,
        mtu: Int,
        ipv4Address: String,
        ipv6Address: String,
        hostBridge: NativeVpnHostBridge?,
    ): Long {
        if (!isAvailable || sourceFd < 0) return 0L
        val ipv4 = runCatching { InetAddress.getByName(ipv4Address).address }.getOrNull()
        val ipv6 = runCatching { InetAddress.getByName(ipv6Address).address }.getOrNull()
        if (ipv4 == null || ipv4.size != 4 || ipv6 == null || ipv6.size != 16) return 0L
        return nativeStartEngine(sourceFd, mode, mtu, ipv4, ipv6, hostBridge)
    }

    fun stopEngine(handle: Long) {
        if (!isAvailable || handle == 0L) return
        nativeStopEngine(handle)
    }

    fun isEngineRunning(handle: Long): Boolean =
        isAvailable && handle != 0L && nativeIsEngineRunning(handle)

    fun readEngineMetricsInto(handle: Long, target: LongArray): Boolean {
        if (!isAvailable || handle == 0L || target.size < METRICS_FIELD_COUNT) return false
        return nativeReadEngineMetricsInto(handle, target)
    }

    fun readEngineMetrics(handle: Long): NativeVpnMetrics? {
        if (!isAvailable || handle == 0L) return null
        val raw = metricsScratch.get()!!
        if (!nativeReadEngineMetricsInto(handle, raw)) return null
        return NativeVpnMetrics(
            tunPackets = raw[0],
            tunBytes = raw[1],
            ipv4Packets = raw[2],
            ipv6Packets = raw[3],
            droppedPackets = raw[4],
            refusedPackets = raw[5],
            uploadBytes = raw[6],
            downloadBytes = raw[7],
            deniedReservations = raw[8],
            activeTcpFlows = raw[9].toInt(),
            activeUdpFlows = raw[10].toInt(),
            dnsCacheHits = raw[11],
            dnsBlockedDomains = raw[12],
            limitedUidCount = raw[13].toInt(),
            pmtuTooBigSent = raw[14],
        )
    }

    fun updatePolicies(
        handle: Long,
        uids: IntArray,
        policies: ByteArray,
        ratesBps: IntArray,
    ): Int {
        if (!isAvailable || handle == 0L) return -1
        return nativeUpdatePolicies(handle, uids, policies, ratesBps)
    }

    fun updateDnsRules(handle: Long, enabled: Boolean, joinedDomains: String): Int {
        if (!isAvailable || handle == 0L) return -1
        return nativeUpdateDnsRules(handle, enabled, joinedDomains)
    }

    fun updateUnderlay(
        handle: Long,
        networkHandle: Long?,
        observedMtu: Int?,
        validated: Boolean,
        dscpOptIn: Boolean,
    ): Boolean {
        if (!isAvailable || handle == 0L) return false
        return nativeUpdateUnderlay(
            handle = handle,
            hasNetwork = networkHandle != null,
            networkHandle = networkHandle ?: 0L,
            observedMtu = observedMtu ?: 0,
            validated = validated,
            dscpOptIn = dscpOptIn,
        )
    }

    @JvmStatic
    external fun nativeStartEngine(
        sourceFd: Int,
        mode: Int,
        mtu: Int,
        ipv4: ByteArray,
        ipv6: ByteArray,
        hostBridge: NativeVpnHostBridge?,
    ): Long

    @JvmStatic
    external fun nativeStopEngine(handle: Long)

    @JvmStatic
    external fun nativeIsEngineRunning(handle: Long): Boolean

    @JvmStatic
    external fun nativeReadEngineMetricsInto(handle: Long, outMetrics: LongArray): Boolean

    @JvmStatic
    external fun nativeUpdatePolicies(
        handle: Long,
        uids: IntArray,
        policies: ByteArray,
        ratesBps: IntArray,
    ): Int

    @JvmStatic
    external fun nativeUpdateDnsRules(
        handle: Long,
        enabled: Boolean,
        joinedDomains: String,
    ): Int

    @JvmStatic
    external fun nativeUpdateUnderlay(
        handle: Long,
        hasNetwork: Boolean,
        networkHandle: Long,
        observedMtu: Int,
        validated: Boolean,
        dscpOptIn: Boolean,
    ): Boolean
}
