package com.thapp.gamebooster.core.net

import kotlin.math.min

open class UidBandwidthLimiter(
    private val nowNanos: () -> Long = System::nanoTime,
) {
    enum class Direction { UPLOAD, DOWNLOAD }

    data class Snapshot(
        val configuredUids: Int,
        val uploadBytes: Long,
        val downloadBytes: Long,
        val deniedReservations: Long,
    )

    private class CreditBucket(
        val rate: Int,
        val capacity: Int,
        startedAt: Long,
    ) {
        var credit: Long = capacity.toLong()
        var lastNanos: Long = startedAt
        var fractional: Long = 0

        fun update(now: Long) {
            if (now <= lastNanos) return

            val elapsed = (now - lastNanos).coerceAtMost(MAX_ELAPSED_NANOS)
            val whole = elapsed / NANOS_PER_SECOND
            val nanos = elapsed % NANOS_PER_SECOND
            val fractionalUnits = nanos * rate.toLong() + fractional
            val refill = whole * rate.toLong() +
                fractionalUnits / NANOS_PER_SECOND
            fractional = fractionalUnits % NANOS_PER_SECOND
            credit = min(capacity.toLong(), credit + refill)
            lastNanos = now
        }

        fun reserve(maxBytes: Int, now: Long): Int {
            update(now)
            val amount = min(maxBytes.toLong(), credit).toInt()
            if (amount > 0) credit -= amount.toLong()
            return amount
        }

        fun refund(bytes: Int) {
            credit = min(capacity.toLong(), credit + bytes.toLong())
        }

        fun available(now: Long): Int {
            update(now)
            return credit.toInt()
        }
    }

    private class Account(
        rate: Int,
        capacity: Int,
        epoch: Long,
    ) {
        val upload = CreditBucket(rate, capacity, epoch)
        val download = CreditBucket(rate, capacity, epoch)
    }

    private val accounts = HashMap<Int, Account>(INITIAL_CAPACITY)
    private var uploadBytes = 0L
    private var downloadBytes = 0L
    private var deniedReservations = 0L

    @Synchronized
    open fun configureUidBandwidthLimit(uid: Int, bytesPerSecond: Int): Boolean {
        if (uid < FIRST_APP_UID ||
            bytesPerSecond !in MIN_RATE..MAX_RATE) return false
        val capacity = (bytesPerSecond / BURST_DIVISOR).coerceIn(
            MIN_BURST_BYTES, MAX_BURST_BYTES,
        )

        accounts[uid] = Account(bytesPerSecond, capacity, nowNanos())
        return true
    }

    @Synchronized
    open fun remove(uid: Int) {
        accounts.remove(uid)
    }

    @Synchronized
    open fun clear() {
        accounts.clear()
    }

    @Synchronized
    open fun hasLimit(uid: Int): Boolean = uid in accounts

    @Synchronized
    open fun available(uid: Int, direction: Direction): Int {
        val account = accounts[uid] ?: return 0
        return pick(account, direction).available(nowNanos())
    }

    @Synchronized
    open fun reserve(uid: Int, direction: Direction, wanted: Int): Int {
        require(wanted >= 0)
        if (wanted == 0) return 0
        val account = accounts[uid] ?: run {
            deniedReservations++
            return 0
        }
        val granted = pick(account, direction).reserve(wanted, nowNanos())
        if (granted == 0) deniedReservations++
        return granted
    }

    @Synchronized
    open fun reserveDatagram(uid: Int, direction: Direction, length: Int): Boolean {
        require(length >= 1)
        val account = accounts[uid] ?: run {
            deniedReservations++
            return false
        }
        val bucket = pick(account, direction)
        bucket.update(nowNanos())
        if (bucket.credit < length.toLong()) {
            deniedReservations++
            return false
        }
        bucket.credit -= length.toLong()
        return true
    }

    @Synchronized
    open fun settle(
        uid: Int,
        direction: Direction,
        reserved: Int,
        actual: Int,
    ): Boolean {
        require(reserved >= 0 && actual in 0..reserved)
        val account = accounts[uid] ?: return false
        pick(account, direction).refund(reserved - actual)
        if (direction == Direction.UPLOAD) uploadBytes += actual.toLong()
        else downloadBytes += actual.toLong()
        return true
    }

    @Synchronized
    open fun commitDatagram(uid: Int, direction: Direction, bytes: Int): Boolean {
        require(bytes >= 0)
        if (uid !in accounts) return false
        if (direction == Direction.UPLOAD) uploadBytes += bytes.toLong()
        else downloadBytes += bytes.toLong()
        return true
    }

    @Synchronized
    open fun refundDatagram(uid: Int, direction: Direction, bytes: Int) {
        require(bytes >= 0)
        accounts[uid]?.let { pick(it, direction).refund(bytes) }
    }

    @Synchronized
    open fun suggestedReceiveWindow(uid: Int, maxWindow: Int = 65535): Int {
        require(maxWindow in 0..65535)
        return min(maxWindow, available(uid, Direction.UPLOAD))
    }

    @Synchronized
    open fun readBandwidthLimiterStats(): Snapshot =
        Snapshot(accounts.size, uploadBytes, downloadBytes, deniedReservations)

    private fun pick(account: Account, direction: Direction) =
        if (direction == Direction.UPLOAD) account.upload else account.download

    companion object {
        const val FIRST_APP_UID = 10_000

        const val MIN_RATE = 1024
        const val MAX_RATE = 16 * 1024 * 1024
        const val MAX_BURST_BYTES = 64 * 1024
        const val MIN_BURST_BYTES = 4 * 1024
        private const val INITIAL_CAPACITY = 32
        private const val BURST_DIVISOR = 4
        private const val NANOS_PER_SECOND = 1_000_000_000L
        private const val MAX_ELAPSED_NANOS = 60_000_000_000L
    }
}
