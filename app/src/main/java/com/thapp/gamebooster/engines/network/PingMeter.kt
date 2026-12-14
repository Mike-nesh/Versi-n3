package com.thapp.gamebooster.engines.network

import com.thapp.gamebooster.R

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PingSample(
    val host: String,
    val port: Int?,
    val roundTripMillis: Long,
    val success: Boolean,
    val failureReason: String?,
    val measuredAtMillis: Long,
)

data class PingResult(
    val samples: List<PingSample>,
    val successCount: Int,
    val failureCount: Int,
    val averageMillis: Double?,
    val minimumMillis: Long?,
    val maximumMillis: Long?,
    val startedAtMillis: Long,
    val finishedAtMillis: Long,
) {
    val isFullySuccessful: Boolean
        get() = failureCount == 0 && successCount > 0
}

@Singleton
class PingMeter @Inject constructor(@ApplicationContext private val context: Context) {

    suspend fun measure(
        host: String,
        attempts: Int = DEFAULT_ATTEMPTS,
        timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
        port: Int? = null,
    ): PingResult = withContext(Dispatchers.IO) {
        val safeAttempts = attempts.coerceIn(1, MAX_ATTEMPTS)
        val safeTimeout = timeoutMillis.coerceIn(MIN_TIMEOUT_MILLIS, MAX_TIMEOUT_MILLIS)
        val startedAt = System.currentTimeMillis()
        val samples = ArrayList<PingSample>(safeAttempts)

        repeat(safeAttempts) {
            samples += singleAttempt(host, port, safeTimeout)
        }

        val successful = samples.filter { sample -> sample.success }
        val failed = samples.filterNot { sample -> sample.success }

        PingResult(
            samples = samples,
            successCount = successful.size,
            failureCount = failed.size,
            averageMillis = successful.takeIf { it.isNotEmpty() }
                ?.map { it.roundTripMillis }
                ?.average(),
            minimumMillis = successful.minOfOrNull { sample -> sample.roundTripMillis },
            maximumMillis = successful.maxOfOrNull { sample -> sample.roundTripMillis },
            startedAtMillis = startedAt,
            finishedAtMillis = System.currentTimeMillis(),
        )
    }

    private fun singleAttempt(
        host: String,
        port: Int?,
        timeoutMillis: Int,
    ): PingSample {
        val measuredAt = System.currentTimeMillis()

        if (host.isBlank()) {
            return PingSample(
                host = host,
                port = port,
                roundTripMillis = 0L,
                success = false,
                failureReason = context.getString(R.string.legacy_message_host_is_empty_38),
                measuredAtMillis = measuredAt,
            )
        }

        val address = try { InetAddress.getByName(host) } catch (_: Exception) { null }
            ?: return PingSample(
                host = host,
                port = port,
                roundTripMillis = 0L,
                success = false,
                failureReason = context.getString(R.string.legacy_message_could_not_resolve_host_1_s_39, host),
                measuredAtMillis = measuredAt,
            )

        if (port != null) {
            return tcpPing(host, address, port, timeoutMillis, measuredAt)
        }

        val icmpStart = System.nanoTime()
        val reachable = try {
            address.isReachable(timeoutMillis)
        } catch (_: Exception) { false }
        val icmpElapsed = (System.nanoTime() - icmpStart) / 1_000_000L

        if (reachable) {
            return PingSample(
                host = host,
                port = null,
                roundTripMillis = icmpElapsed,
                success = true,
                failureReason = null,
                measuredAtMillis = measuredAt,
            )
        }

        val tcpFallbackPort = DEFAULT_TCP_FALLBACK_PORT
        val fallback = tcpPing(host, address, tcpFallbackPort, timeoutMillis, measuredAt)
        if (fallback.success) {
            return fallback
        }

        return PingSample(
            host = host,
            port = null,
            roundTripMillis = 0L,
            success = false,
            failureReason = context.getString(R.string
                .legacy_message_icmp_unavailable_tcp_port_1_s_also_did_not_respond_40, (tcpFallbackPort).toString()),
            measuredAtMillis = measuredAt,
        )
    }

    private fun tcpPing(
        host: String,
        address: InetAddress,
        port: Int,
        timeoutMillis: Int,
        measuredAt: Long,
    ): PingSample {
        val start = System.nanoTime()
        return try {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(address, port), timeoutMillis)
                val elapsed = (System.nanoTime() - start) / 1_000_000L
                PingSample(
                    host = host,
                    port = port,
                    roundTripMillis = elapsed,
                    success = true,
                    failureReason = null,
                    measuredAtMillis = measuredAt,
                )
            }
        } catch (throwable: Throwable) {
            PingSample(
                host = host,
                port = port,
                roundTripMillis = 0L,
                success = false,
                failureReason = throwable.message ?: context.getString(R.string
                    .legacy_message_tcp_connection_to_1_s_2_s_failed_41, host, (port).toString()),
                measuredAtMillis = measuredAt,
            )
        }
    }

    private companion object {
        const val DEFAULT_ATTEMPTS = 5
        const val MAX_ATTEMPTS = 20
        const val DEFAULT_TIMEOUT_MILLIS = 1500
        const val MIN_TIMEOUT_MILLIS = 250
        const val MAX_TIMEOUT_MILLIS = 10_000
        const val DEFAULT_TCP_FALLBACK_PORT = 443
    }
}
