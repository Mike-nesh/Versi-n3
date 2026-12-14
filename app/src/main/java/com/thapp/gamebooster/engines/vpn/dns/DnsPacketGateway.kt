package com.thapp.gamebooster.engines.vpn.dns

import com.thapp.gamebooster.core.net.DnsDomainRules
import com.thapp.gamebooster.core.net.DnsResponseCache
import com.thapp.gamebooster.core.net.DnsWireCodec
import com.thapp.gamebooster.core.net.UdpPacketCodec
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

class DnsPacketGateway(
    initialRules: DnsDomainRules = DnsDomainRules(),
    private val cache: DnsResponseCache = DnsResponseCache(),
) {
    sealed interface QueryDecision {
        data class LocalReply(val byteCount: Int) : QueryDecision
        data class Forward(val question: DnsWireCodec.Question) : QueryDecision
        data object Reject : QueryDecision
    }

    data class Stats(
        val cacheHits: Long,
        val deniedDomains: Long,
        val forwardedQueries: Long,
        val invalidQueries: Long,
        val invalidResponses: Long,
    )

    @Volatile private var rules = initialRules
    private val cacheHits = AtomicLong()
    private val deniedDomains = AtomicLong()
    private val forwardedQueries = AtomicLong()
    private val invalidQueries = AtomicLong()
    private val invalidResponses = AtomicLong()

    fun updateRules(value: DnsDomainRules) {
        rules = value
        cache.clear()
    }

    fun query(
        resolverFlow: UdpPacketCodec.FlowKey,
        packet: ByteBuffer,
        payloadStart: Int,
        payloadBytes: Int,
        localReply: ByteBuffer,
        ownerUid: Int = 0,
    ): QueryDecision {
        if (resolverFlow.destinationPort != DNS_PORT) return QueryDecision.Reject
        val parsed = (
            DnsWireCodec.readQuery(packet, payloadStart, payloadBytes)
                ?: DnsWireCodec.readQueryOpaque(packet, payloadStart, payloadBytes)
            ) ?: run {
            invalidQueries.incrementAndGet()
            return QueryDecision.Reject
        }
        if (rules.denies(parsed.name)) {
            deniedDomains.incrementAndGet()
            val size = DnsWireCodec.writeNxDomain(parsed, localReply)
            return if (size > 0) QueryDecision.LocalReply(size)
            else QueryDecision.Reject
        }
        val size = cache.lookup(resolver(resolverFlow, ownerUid), parsed, localReply)
        if (size > 0) {
            cacheHits.incrementAndGet()
            return QueryDecision.LocalReply(size)
        }
        forwardedQueries.incrementAndGet()
        return QueryDecision.Forward(parsed)
    }

    fun response(
        resolverFlow: UdpPacketCodec.FlowKey,
        outstanding: DnsWireCodec.Question?,
        packet: ByteBuffer,
        payloadBytes: Int,
        ownerUid: Int = 0,
    ): Boolean {
        if (resolverFlow.destinationPort != DNS_PORT ||
            outstanding == null ||
            rules.denies(outstanding.name) ||
            !DnsWireCodec.matchesReply(outstanding, packet, 0, payloadBytes)) {
            invalidResponses.incrementAndGet()
            return false
        }
        cache.put(resolver(resolverFlow, ownerUid), outstanding, packet, 0, payloadBytes)
        return true
    }

    fun readDnsGatewayStats(): Stats = Stats(
        cacheHits.get(),
        deniedDomains.get(),
        forwardedQueries.get(),
        invalidQueries.get(),
        invalidResponses.get(),
    )

    fun clear() = cache.clear()

    private fun resolver(flow: UdpPacketCodec.FlowKey, ownerUid: Int) =
        DnsResponseCache.Resolver(
            version = flow.version,
            destinationHigh = flow.destinationHigh,
            destinationLow = flow.destinationLow,
            destinationPort = flow.destinationPort,
            sourceHigh = flow.sourceHigh,
            sourceLow = flow.sourceLow,
            sourcePort = 0,
            ownerUid = ownerUid,
        )

    private companion object {
        const val DNS_PORT = 53
    }
}
