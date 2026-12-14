package com.thapp.gamebooster.core.net

import java.nio.ByteBuffer
import java.util.LinkedHashMap

class DnsResponseCache(
    private val nanoTime: () -> Long = System::nanoTime,
) {
    data class Resolver(
        val version: Int,
        val destinationHigh: Long,
        val destinationLow: Long,
        val destinationPort: Int,
        val sourceHigh: Long = 0L,
        val sourceLow: Long = 0L,

        val sourcePort: Int = 0,
        val ownerUid: Int = 0,
    )

    private data class Key(val resolver: Resolver, val wireQuestion: String)
    private data class Stored(
        val data: ByteArray,
        val offsets: IntArray,
        val originalTtls: IntArray,
        val storedAtNanos: Long,
        val maxAgeSeconds: Long,
    )

    private val entries = object : LinkedHashMap<Key, Stored>(
        INITIAL_CAPACITY, 0.75f, true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Key, Stored>?,
        ): Boolean = size > MAX_ENTRIES
    }

    @Synchronized
    fun lookup(
        resolver: Resolver,
        question: DnsWireCodec.Question,
        output: ByteBuffer,
    ): Int {
        if (!question.cacheEligible) return 0
        val key = Key(resolver, question.wireKey)
        val item = entries[key] ?: return 0
        val elapsedNanos = nanoTime() - item.storedAtNanos
        val ageSeconds = if (elapsedNanos < 0) item.maxAgeSeconds
            else elapsedNanos / ONE_SECOND_NANOS
        if (ageSeconds >= item.maxAgeSeconds ||
            item.data.size > output.capacity()) {
            entries.remove(key)
            return 0
        }
        output.clear()
        for (i in item.data.indices) output.put(i, item.data[i])
        output.position(0)
        output.limit(item.data.size)
        DnsWireCodec.patchTransactionId(output, question.transactionId)
        for (i in item.offsets.indices) {
            val remainder = item.originalTtls[i].toLong() - ageSeconds
            if (remainder <= 0) {
                entries.remove(key)
                return 0
            }
            DnsWireCodec.patchTtl(output, item.offsets[i], remainder)
        }
        return item.data.size
    }

    @Synchronized
    fun put(
        resolver: Resolver,
        question: DnsWireCodec.Question,
        reply: ByteBuffer,
        start: Int,
        size: Int,
    ): Boolean {
        if (!question.cacheEligible || size !in 1..DnsWireCodec.MAX_MESSAGE_BYTES)
            return false
        val positive = DnsWireCodec.positiveAnswer(
            question, reply, start, size,
        ) ?: return false
        val expirySeconds = positive.positiveMinimumTtl
            .coerceIn(1L, MAX_CACHE_TTL_SECONDS)
        val copy = ByteArray(size)
        for (i in 0 until size) copy[i] = reply.get(start + i)
        entries[Key(resolver, question.wireKey)] = Stored(
            copy,
            positive.ttlOffsets,
            positive.originalTtls,
            nanoTime(),
            expirySeconds,
        )
        return true
    }

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        const val MAX_ENTRIES = 512
        const val MAX_CACHE_TTL_SECONDS = 300L
        private const val INITIAL_CAPACITY = 64
        private const val ONE_SECOND_NANOS = 1_000_000_000L
    }
}
