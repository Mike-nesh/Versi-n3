package com.thapp.gamebooster.core.time

import com.thapp.gamebooster.presentation.AppStrings
import com.thapp.gamebooster.R

internal object NtpProtocol {

    private const val MILLIS_PER_SECOND = 1_000L
    private const val NTP_FRACTION_SCALE = 0x1_0000_0000L
    private const val NTP_WORD_BYTES = 4
    private const val LAST_WORD_BYTE = NTP_WORD_BYTES - 1
    private const val BITS_PER_BYTE = 8
    private const val UNSIGNED_BYTE_MASK_LONG = 0xFFL
    private const val UNSIGNED_BYTE_MASK_INT = 0xFF
    private const val NTP_MIN_REPLY_BYTES = 48
    private const val MAX_ROUND_TRIP_MILLIS = 8_000L
    private const val LEAP_INDICATOR_SHIFT = 6
    private const val UNSYNC_LEAP_INDICATOR = 3
    private const val VERSION_SHIFT = 3
    private const val HEADER_FIELD_MASK = 7
    private const val MIN_SUPPORTED_VERSION = 3
    private const val MAX_SUPPORTED_VERSION = 4
    private const val SERVER_MODE = 4
    private const val MAX_SERVER_STRATUM = 15
    private const val TIMESTAMP_BYTES = 8
    private const val ORIGIN_TIMESTAMP_START = 24
    private const val ORIGIN_TIMESTAMP_END = 32
    private const val RECEIVE_TIMESTAMP_START = 32
    private const val TRANSMIT_TIMESTAMP_START = 40
    private const val SERVER_TIME_TOLERANCE_MILLIS = 1_000L

    private const val EPOCH_OFFSET = 2208988800L
    private const val MAX_OFFSET_MILLIS = 24 * 60 * 60 * MILLIS_PER_SECOND

    fun writeTimestamp(buffer: ByteArray, offset: Int, millis: Long) {
        val seconds = millis / MILLIS_PER_SECOND + EPOCH_OFFSET
        val fraction = (millis % MILLIS_PER_SECOND) * NTP_FRACTION_SCALE / MILLIS_PER_SECOND
        write32(buffer, offset, seconds)
        write32(buffer, offset + NTP_WORD_BYTES, fraction)
    }

    private fun write32(buffer: ByteArray, offset: Int, value: Long) {
        for (i in 0..LAST_WORD_BYTE) buffer[offset + i] = (value shr ((LAST_WORD_BYTE - i) * BITS_PER_BYTE)).toByte()
    }

    private fun read32(buffer: ByteArray, offset: Int): Long =
        (0..LAST_WORD_BYTE).fold(0L) { value, i -> (value shl BITS_PER_BYTE) or (buffer[offset + i].toLong(
            ) and UNSIGNED_BYTE_MASK_LONG) }

    private fun timestamp(strings: AppStrings, buffer: ByteArray, offset: Int): Long {
        val seconds = read32(buffer, offset)
        val fraction = read32(buffer, offset + NTP_WORD_BYTES)
        require(seconds != 0L || fraction != 0L) { strings.get(R.string.lowlevel_message_empty_ntp_timestamp_20) }
        return (seconds - EPOCH_OFFSET) * MILLIS_PER_SECOND + fraction * MILLIS_PER_SECOND / NTP_FRACTION_SCALE
    }

    fun validateAndReadTime(strings: AppStrings, response: ByteArray, length: Int, requestTimestamp: ByteArray,
        requestTimeMillis: Long, roundTripMillis: Long): Long {
        require(length in NTP_MIN_REPLY_BYTES..response.size) { strings.get(
            R.string.lowlevel_message_truncated_ntp_response_21) }
        require(roundTripMillis in 0..MAX_ROUND_TRIP_MILLIS) { strings.get(
            R.string.lowlevel_message_invalid_ntp_latency_22) }
        val header = response[0].toInt() and UNSIGNED_BYTE_MASK_INT
        require(header ushr LEAP_INDICATOR_SHIFT != UNSYNC_LEAP_INDICATOR) { strings.get(
            R.string.lowlevel_message_ntp_server_is_unsynchronized_23) }
        require((header ushr VERSION_SHIFT) and HEADER_FIELD_MASK in MIN_SUPPORTED_VERSION..MAX_SUPPORTED_VERSION && header and HEADER_FIELD_MASK == SERVER_MODE) { strings.get(R.string
            .lowlevel_message_invalid_ntp_mode_or_version_24) }
        require((response[1].toInt() and UNSIGNED_BYTE_MASK_INT) in 1..MAX_SERVER_STRATUM) { strings.get(R.string
            .lowlevel_message_invalid_ntp_stratum_25) }
        require(requestTimestamp.size == TIMESTAMP_BYTES &&
            response.copyOfRange(ORIGIN_TIMESTAMP_START, ORIGIN_TIMESTAMP_END).contentEquals(
                requestTimestamp)) { strings.get(R.string
                .lowlevel_message_ntp_response_belongs_to_another_request_26) }
        val received = timestamp(strings, response, RECEIVE_TIMESTAMP_START)
        val transmitted = timestamp(strings, response, TRANSMIT_TIMESTAMP_START)
        require(transmitted >= received && transmitted - received <= roundTripMillis + SERVER_TIME_TOLERANCE_MILLIS) {
            strings.get(R.string.lowlevel_message_inconsistent_ntp_timestamps_27)
        }
        val localResponseTime = requestTimeMillis + roundTripMillis
        val offset = ((received - requestTimeMillis) + (transmitted - localResponseTime)) / 2
        require(offset in -MAX_OFFSET_MILLIS..MAX_OFFSET_MILLIS) { strings.get(R.string
            .lowlevel_message_excessive_ntp_offset_check_the_device_clock_28) }
        return localResponseTime + offset
    }
}
