package com.thapp.gamebooster.core.time

import com.thapp.gamebooster.presentation.AppStrings
import com.thapp.gamebooster.R

import android.os.SystemClock
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class NtpSample(
    val serverHost: String,
    val networkTimeMillis: Long,
    val elapsedRealtimeMillis: Long,
    val roundTripMillis: Long,
)

sealed interface NtpSyncResult {
    data class Success(val sample: NtpSample) : NtpSyncResult
    data class Unavailable(val reason: String) : NtpSyncResult
}

@Singleton
class NtpClient @Inject constructor(private val strings: AppStrings,
    private val dispatcherProvider: DispatcherProvider,
) {

    suspend fun requestTime(
        servers: List<String> = DEFAULT_NTP_SERVERS,
        timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    ): NtpSyncResult = withContext(dispatcherProvider.io) {
        val safeTimeout = timeoutMillis.coerceIn(MIN_TIMEOUT_MILLIS, MAX_TIMEOUT_MILLIS)
        var lastError = strings.get(R.string.lowlevel_message_no_ntp_servers_specified_14)

        for (host in servers.take(5)) {
            currentCoroutineContext().ensureActive()
            if (host.isBlank()) continue
            val outcome = runCatching {
                querySingleServer(host.trim(), safeTimeout)
            }
            val sample = outcome.getOrNull()
            if (sample != null) {
                return@withContext NtpSyncResult.Success(sample)
            }
            lastError = outcome.exceptionOrNull()?.message
                ?: strings.get(R.string.lowlevel_message_ntp_query_failed_for_1_s_15, host)
        }

        NtpSyncResult.Unavailable(lastError)
    }

    private fun querySingleServer(host: String, timeoutMillis: Int): NtpSample {
        val address = InetAddress.getByName(host)
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMillis

            socket.connect(address, NTP_PORT)
            val request = ByteArray(NTP_PACKET_SIZE)
            request[0] = NTP_MODE_CLIENT.toByte()
            val requestTime = System.currentTimeMillis()
            val requestTicks = SystemClock.elapsedRealtime()
            NtpProtocol.writeTimestamp(request, TRANSMIT_TIME_OFFSET, requestTime)

            val nonce = ByteArray(2).also { java.security.SecureRandom().nextBytes(it) }
            request[46] = nonce[0]
            request[47] = nonce[1]
            val requestTimestamp = request.copyOfRange(40, 48)
            socket.send(DatagramPacket(request, request.size))
            val response = ByteArray(512)
            val packet = DatagramPacket(response, response.size)
            socket.receive(packet)
            require(packet.address == address && packet.port == NTP_PORT) { strings.get(R.string
                .lowlevel_message_unexpected_ntp_source_16) }
            val responseTicks = SystemClock.elapsedRealtime()
            val roundTrip = responseTicks - requestTicks
            val time = NtpProtocol.validateAndReadTime(strings, response, packet.length,
                requestTimestamp, requestTime, roundTrip)
            return NtpSample(host, time, responseTicks, roundTrip)
        }
    }

    companion object {
        const val NTP_PORT = 123
        const val NTP_PACKET_SIZE = 48
        const val NTP_MODE_CLIENT = 0x1B

        const val TRANSMIT_TIME_OFFSET = 40

        const val DEFAULT_TIMEOUT_MILLIS = 2500
        const val MIN_TIMEOUT_MILLIS = 500
        const val MAX_TIMEOUT_MILLIS = 8000

        val DEFAULT_NTP_SERVERS: List<String> = listOf(
            "time.google.com",
            "time.cloudflare.com",
            "pool.ntp.org",
        )
    }
}
