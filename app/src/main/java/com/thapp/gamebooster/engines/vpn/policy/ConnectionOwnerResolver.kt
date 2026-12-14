package com.thapp.gamebooster.engines.vpn.policy

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.system.OsConstants
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import javax.inject.Inject
import javax.inject.Singleton
import java.util.concurrent.atomic.AtomicLong

private const val MAX_OWNER_CACHE_ENTRIES = 1_024
private const val MIN_EPHEMERAL_PORT = 1
private const val MAX_NETWORK_PORT = 65_535
private const val IPV4_BYTES = 4
private const val IPV6_BYTES = 16
private const val PROC_READ_BUFFER_BYTES = 4_096
private const val MIN_PROC_LINE_CHARS = 16
private const val MIN_PROC_FIELDS = 10
private const val PROC_UID_FIELD = 7
private const val IPV6_WORD_BYTES = 4
private const val IPV6_WORD_LAST_OFFSET = 3
private const val UNSIGNED_BYTE_MASK = 0xFF
private const val HEX_DIGIT_SHIFT = 4
private const val HEX_RADIX = 16
private const val PORT_HEX_DIGITS = 4

data class NetFlowKey(
    val protocol: Int,
    val localIp: InetAddress,
    val localPort: Int,
    val remoteIp: InetAddress,
    val remotePort: Int,
)

@Singleton
class ConnectionOwnerResolver @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val manager by lazy {
        context.getSystemService(ConnectivityManager::class.java)
    }

    private data class Cached(val uid: Int, val untilElapsed: Long)

    private val cache = LruCache<NetFlowKey, Cached>(MAX_OWNER_CACHE_ENTRIES)
    private val cacheGeneration = AtomicLong(0L)

    fun resolve(flow: NetFlowKey, bypassCache: Boolean = false): Int? {
        if (flow.protocol != OsConstants.IPPROTO_TCP &&
            flow.protocol != OsConstants.IPPROTO_UDP) return null
        if (flow.localPort !in MIN_EPHEMERAL_PORT..MAX_NETWORK_PORT ||
            flow.remotePort !in MIN_EPHEMERAL_PORT..MAX_NETWORK_PORT) return null
        val generation = cacheGeneration.get()
        val now = SystemClock.elapsedRealtime()
        if (!bypassCache) {
            val cached = cache.get(flow)
            if (cached != null && cached.untilElapsed >= now) return cached.uid
        }

        val uid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                manager?.getConnectionOwnerUid(
                    flow.protocol,
                    InetSocketAddress(flow.localIp, flow.localPort),
                    InetSocketAddress(flow.remoteIp, flow.remotePort),
                )?.takeIf { it >= 0 }
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        } else {
            resolveLegacyProcNet(flow)
        }
        if (cacheGeneration.get() == generation) {
            if (uid != null) {
                cache.put(flow, Cached(uid, SystemClock.elapsedRealtime() + CACHE_TTL_MS))
            } else if (bypassCache) {
                cache.remove(flow)
            }
        }
        return uid
    }

    fun clear() {
        cacheGeneration.incrementAndGet()
        cache.evictAll()
    }

    fun canResolveOwners(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        manager != null
    } else {
        File("/proc/net/tcp").canRead() || File("/proc/net/udp").canRead()
    }

    private fun resolveLegacyProcNet(flow: NetFlowKey): Int? {
        val localRaw = flow.localIp.address
        val remoteRaw = flow.remoteIp.address
        val isIpv4 = localRaw.size == IPV4_BYTES && remoteRaw.size == IPV4_BYTES
        val primaryFile = when (flow.protocol) {
            OsConstants.IPPROTO_TCP -> if (isIpv4) "/proc/net/tcp" else "/proc/net/tcp6"
            OsConstants.IPPROTO_UDP -> if (isIpv4) "/proc/net/udp" else "/proc/net/udp6"
            else -> return null
        }
        val direct = searchProcFile(
            primaryFile,
            encodeProcEndpointBytes(localRaw, flow.localPort),
            encodeProcEndpointBytes(remoteRaw, flow.remotePort),
        )
        if (direct != null || !isIpv4) return direct

        val mappedFile = if (flow.protocol == OsConstants.IPPROTO_TCP) {
            "/proc/net/tcp6"
        } else {
            "/proc/net/udp6"
        }
        return searchProcFile(
            mappedFile,
            encodeProcEndpointBytes(toIpv4MappedV6(localRaw), flow.localPort),
            encodeProcEndpointBytes(toIpv4MappedV6(remoteRaw), flow.remotePort),
        )
    }

    private fun searchProcFile(
        file: String,
        expectedLocal: String,
        expectedRemote: String,
    ): Int? = try {
        var owner: Int? = null
        File(file).bufferedReader(Charsets.US_ASCII, PROC_READ_BUFFER_BYTES).use { reader ->
            reader.readLine()
            var linesRemaining = MAX_PROC_LINES
            while (linesRemaining-- > 0) {
                val line = reader.readLine() ?: break
                if (line.length !in MIN_PROC_LINE_CHARS..MAX_LINE_CHARS) continue
                val fields = line.trim().split(PROC_WHITESPACE)
                if (fields.size < MIN_PROC_FIELDS ||
                    !fields[1].equals(expectedLocal, ignoreCase = true) ||
                    !fields[2].equals(expectedRemote, ignoreCase = true)) continue
                val discovered = fields[PROC_UID_FIELD].toIntOrNull()
                    ?.takeIf { it >= 0 } ?: continue
                if (owner != null && owner != discovered) return null
                owner = discovered
            }
        }
        owner
    } catch (_: Exception) {
        null
    }

    private fun toIpv4MappedV6(ipv4: ByteArray): ByteArray {
        val mapped = ByteArray(IPV6_BYTES)
        mapped[10] = 0xFF.toByte()
        mapped[11] = 0xFF.toByte()
        System.arraycopy(ipv4, 0, mapped, 12, IPV4_BYTES)
        return mapped
    }

    internal fun encodeProcEndpointBytes(raw: ByteArray, port: Int): String {
        require(raw.size == IPV4_BYTES || raw.size == IPV6_BYTES)
        require(port in 0..MAX_NETWORK_PORT)
        val host = buildString(raw.size * 2) {
            for (group in raw.indices step IPV6_WORD_BYTES) {
                for (offset in IPV6_WORD_LAST_OFFSET downTo 0) {
                    val n = raw[group + offset].toInt() and UNSIGNED_BYTE_MASK
                    append(HEX[n ushr HEX_DIGIT_SHIFT])
                    append(HEX[n and 0xf])
                }
            }
        }
        return host + ":" + port.toString(HEX_RADIX).uppercase()
            .padStart(PORT_HEX_DIGITS, '0')
    }

    private companion object {
        const val CACHE_TTL_MS = 1_000L
        const val MAX_PROC_LINES = 16_384
        const val MAX_LINE_CHARS = 512
        val PROC_WHITESPACE = Regex("\\s+")
        const val HEX = "0123456789ABCDEF"
    }
}
