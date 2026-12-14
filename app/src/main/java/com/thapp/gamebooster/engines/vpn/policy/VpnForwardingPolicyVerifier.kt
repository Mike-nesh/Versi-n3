package com.thapp.gamebooster.engines.vpn.policy

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.system.OsConstants
import android.util.LruCache
import com.thapp.gamebooster.core.net.AppNetPolicy
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.core.net.FlowQosClass
import com.thapp.gamebooster.core.net.OneShotScopeLease
import com.thapp.gamebooster.core.net.TcpPacketCodec
import com.thapp.gamebooster.core.net.UdpPacketCodec
import com.thapp.gamebooster.core.net.UidBandwidthLimiter
import com.thapp.gamebooster.core.net.VpnAdmissionReason
import com.thapp.gamebooster.core.net.VpnFlowAdmission
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.session.profile.GameProfileRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

private const val IPV4_VERSION = 4
private const val IPV6_VERSION = 6
private const val IPV4_ADDRESS_BYTES = 4
private const val IPV6_ADDRESS_BYTES = 16
private const val IPV6_WORD_BYTES = 8
private const val BITS_PER_BYTE = 8

@Singleton
@Suppress("UnusedPrivateProperty")
class VpnForwardingPolicyVerifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val policyRepository: AppNetPolicyRepository,
    private val gameProfiles: GameProfileRepository,
    private val neverOptimize: NeverOptimizeList,
    private val ownerResolver: ConnectionOwnerResolver,
) {
    data class Scope(
        val revision: Long,
        val repositoryMutationRevision: Long,
        val capturedPackages: Set<String>,
        val admission: VpnFlowAdmission,
        val throttleRatesByUid: Map<Int, Int> = emptyMap(),
        val blockedPackages: Set<String> = emptySet(),
    )

    private data class CachedUidPackages(
        val packages: Set<String>?,
        val expiresAtElapsedMs: Long,
    )

    private val nextRevision = AtomicLong(1L)
    private val prepared = OneShotScopeLease<Scope>()
    private val installed = AtomicReference<Scope?>(null)
    private val installedLimiter = AtomicReference<UidBandwidthLimiter?>(null)
    private val uidPackagesCache = LruCache<Int, CachedUidPackages>(UID_PACKAGES_CACHE_SIZE)

    @Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount")
    suspend fun prepareMixedScope(): Scope? {
        prepared.revokeScopeLease()
        val mutationBefore = policyRepository.currentMutationRevision()
        val policies = policyRepository.readAppNetRules()
        val excludedPackages = setOf(context.packageName)
        val pm = context.packageManager
        val allowCandidates = policies.values
            .filter {
                it.policy == AppNetPolicy.ALLOW ||
                    it.policy == AppNetPolicy.BLOCK ||
                    (it.policy == AppNetPolicy.THROTTLE &&
                        it.limitBytesPerSecond?.let { rate ->
                            rate in UidBandwidthLimiter.MIN_RATE..UidBandwidthLimiter.MAX_RATE
                        } == true)
            }
            .map { it.packageName }
            .filter { it !in excludedPackages }
            .filter { AppNetRule.isValidPackage(it) }
            .toSet()
        if (allowCandidates.isEmpty()) return null

        val ownerGroups = linkedMapOf<Int, Set<String>>()
        val captured = linkedSetOf<String>()
        val throttleRates = linkedMapOf<Int, Int>()
        val blocked = linkedSetOf<String>()
        val uninstalled = hashSetOf<String>()
        for (pkg in allowCandidates.sorted()) {
            val appInfo = try {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                uninstalled.add(pkg)
                continue
            } catch (_: SecurityException) {
                continue
            }
            val uid = appInfo.uid
            if (uid < 0) continue
            val group = runCatching { pm.getPackagesForUid(uid)?.toSet() }.getOrNull()
                ?.takeIf { pkg in it } ?: setOf(pkg)
            if (group.any { it in excludedPackages }) continue
            val rule = policies[pkg] ?: continue
            if (rule.policy == AppNetPolicy.BYPASS) continue
            if (rule.policy == AppNetPolicy.THROTTLE) {
                val rate = rule.limitBytesPerSecond ?: continue
                if (rate !in UidBandwidthLimiter.MIN_RATE..UidBandwidthLimiter.MAX_RATE) continue
                val existingRate = throttleRates[uid]
                if (existingRate == null || rate < existingRate) {
                    throttleRates[uid] = rate
                }
            }
            if (rule.policy == AppNetPolicy.BLOCK) blocked.add(pkg)
            ownerGroups[uid] = group
            captured.add(pkg)
        }
        if (captured.isEmpty() ||
            mutationBefore != policyRepository.currentMutationRevision()) {
            return null
        }
        val installedBlockedRequested = policies.values.asSequence()
            .filter { it.policy == AppNetPolicy.BLOCK }
            .map { it.packageName }
            .filter { it !in excludedPackages }
            .filter { it !in uninstalled }
            .toSet()
        if (!captured.containsAll(installedBlockedRequested)) return null

        val revision = nextRevision.getAndIncrement()
        val admission = VpnFlowAdmission(
            revision = revision,
            capturedPackages = captured,
            policies = policies.mapValues { it.value.policy },
            protectedPackages = excludedPackages,
            packagesByUid = ownerGroups,
            verifiedThrottleUids = throttleRates.keys,
        )
        return Scope(
            revision = revision,
            repositoryMutationRevision = mutationBefore,
            capturedPackages = Collections.unmodifiableSet(LinkedHashSet(captured)),
            admission = admission,
            throttleRatesByUid = Collections.unmodifiableMap(LinkedHashMap(throttleRates)),
            blockedPackages = Collections.unmodifiableSet(LinkedHashSet(blocked)),
        ).also(prepared::publishLeaseScope)
    }

    @Synchronized
    fun installHybridVerified(
        scope: Scope,
        actualVpnAllowedPackages: Set<String>,
        fullTransportReady: Boolean,
        limiter: UidBandwidthLimiter,
    ): Boolean {
        if (!fullTransportReady || installed.get() != null ||
            scope.repositoryMutationRevision != policyRepository.currentMutationRevision() ||
            scope.revision != scope.admission.revision ||
            scope.capturedPackages.isEmpty() ||
            scope.capturedPackages != actualVpnAllowedPackages) {
            return false
        }
        if (!prepared.consume(scope)) return false
        limiter.clear()
        for ((uid, rate) in scope.throttleRatesByUid) {
            if (!limiter.configureUidBandwidthLimit(uid, rate)) {
                limiter.clear()
                return false
            }
        }
        if (scope.repositoryMutationRevision != policyRepository.currentMutationRevision() ||
            !installed.compareAndSet(null, scope)) {
            limiter.clear()
            return false
        }
        installedLimiter.set(limiter)
        ownerResolver.clear()
        clearUidPackagesCache()
        return true
    }

    @Synchronized
    fun revokeForwardingApproval() {
        prepared.revokeScopeLease()
        installed.set(null)
        installedLimiter.getAndSet(null)?.clear()
        ownerResolver.clear()
        clearUidPackagesCache()
    }

    @Synchronized
    fun revokeIfRevision(expectedRevision: Long) {
        val previous = installed.get() ?: return
        if (previous.revision == expectedRevision &&
            installed.compareAndSet(previous, null)) {
            installedLimiter.getAndSet(null)?.clear()
            ownerResolver.clear()
            clearUidPackagesCache()
        }
    }

    fun currentMutationRevisionMatches(scope: Scope): Boolean =
        scope.repositoryMutationRevision == policyRepository.currentMutationRevision()

    fun isScopeStillCurrent(expectedRevision: Long): Boolean {
        val scope = installed.get() ?: return false
        return scope.revision == expectedRevision &&
            scope.repositoryMutationRevision == policyRepository.currentMutationRevision() &&
            installed.get() === scope
    }

    fun permitTcp(
        key: TcpPacketCodec.FlowKey,
        transportReady: Boolean,
        expectedRevision: Long,
        bypassOwnerCache: Boolean = false,
    ): Boolean = classifyTcp(key, transportReady, expectedRevision, bypassOwnerCache).let {
        it == FlowQosClass.Unmetered || it is FlowQosClass.Limited
    }

    fun classifyTcp(
        key: TcpPacketCodec.FlowKey,
        transportReady: Boolean,
        expectedRevision: Long,
        bypassOwnerCache: Boolean = false,
    ): FlowQosClass = authorize(
        version = key.version,
        sourceHigh = key.sourceHigh,
        sourceLow = key.sourceLow,
        destinationHigh = key.destinationHigh,
        destinationLow = key.destinationLow,
        sourcePort = key.sourcePort,
        destinationPort = key.destinationPort,
        protocol = OsConstants.IPPROTO_TCP,
        transportReady = transportReady,
        expectedRevision = expectedRevision,
        bypassOwnerCache = bypassOwnerCache,
    )

    fun permitUdp(
        key: UdpPacketCodec.FlowKey,
        transportReady: Boolean,
        expectedRevision: Long,
    ): Boolean = classifyUdp(key, transportReady, expectedRevision).let {
        it == FlowQosClass.Unmetered || it is FlowQosClass.Limited
    }

    fun classifyUdp(
        key: UdpPacketCodec.FlowKey,
        transportReady: Boolean,
        expectedRevision: Long,
    ): FlowQosClass = authorize(
        version = key.version,
        sourceHigh = key.sourceHigh,
        sourceLow = key.sourceLow,
        destinationHigh = key.destinationHigh,
        destinationLow = key.destinationLow,
        sourcePort = key.sourcePort,
        destinationPort = key.destinationPort,
        protocol = OsConstants.IPPROTO_UDP,
        transportReady = transportReady,
        expectedRevision = expectedRevision,
    )

    fun resolveOwnerUidForUdp(
        key: UdpPacketCodec.FlowKey,
        expectedRevision: Long,
    ): Int? {
        val scope = installed.get() ?: return null
        if (scope.revision != expectedRevision ||
            scope.repositoryMutationRevision != policyRepository.currentMutationRevision()) {
            return null
        }
        val source = address(key.version, key.sourceHigh, key.sourceLow) ?: return null
        val destination = address(key.version, key.destinationHigh, key.destinationLow) ?: return null
        val observed = ownerResolver.resolve(
            NetFlowKey(OsConstants.IPPROTO_UDP, source, key.sourcePort, destination, key.destinationPort),
        )
        return observed ?: scope.admission.singletonCapturedUid()
    }

    @Suppress(
        "ComplexMethod",
        "CyclomaticComplexMethod",
        "LongMethod",
        "LongParameterList",
        "MagicNumber",
        "ReturnCount",
    )
    private fun authorize(
        version: Int,
        sourceHigh: Long,
        sourceLow: Long,
        destinationHigh: Long,
        destinationLow: Long,
        sourcePort: Int,
        destinationPort: Int,
        protocol: Int,
        transportReady: Boolean,
        expectedRevision: Long,
        bypassOwnerCache: Boolean = false,
    ): FlowQosClass {
        if (!transportReady || (version != IPV4_VERSION && version != IPV6_VERSION)) {
            return FlowQosClass.Denied
        }
        val scope = installed.get() ?: return FlowQosClass.Denied
        if (scope.revision != expectedRevision ||
            scope.repositoryMutationRevision != policyRepository.currentMutationRevision()) {
            return FlowQosClass.Denied
        }
        val source = address(version, sourceHigh, sourceLow) ?: return FlowQosClass.Denied
        val destination = address(version, destinationHigh, destinationLow)
            ?: return FlowQosClass.Denied
        val flow = NetFlowKey(protocol, source, sourcePort, destination, destinationPort)
        val observedUid = ownerResolver.resolve(flow, bypassCache = bypassOwnerCache)
        val pinnedUid = scope.admission.singletonCapturedUid()
        val uid = observedUid ?: pinnedUid
        if (uid == null) {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q &&
                transportReady &&
                installed.get() === scope) {
                if (scope.blockedPackages.containsAll(scope.capturedPackages)) {
                    return FlowQosClass.Blocked
                }
                if (scope.blockedPackages.isEmpty() && scope.admission.allCapturedAreAllow()) {
                    return FlowQosClass.Unmetered
                }
                val fallbackThrottleUid = scope.admission.singleUniformThrottleUid()
                if (fallbackThrottleUid != null &&
                    scope.blockedPackages.isEmpty() &&
                    installedLimiter.get()?.hasLimit(fallbackThrottleUid) == true) {
                    return FlowQosClass.Limited(fallbackThrottleUid)
                }
            }
            return FlowQosClass.Denied
        }
        val current = resolveCurrentPackagesForUid(uid)
        val admission = scope.admission.decide(
            ownerUid = uid,
            currentPackagesForUid = current,
            expectedRevision = expectedRevision,
            transportReady = installed.get() === scope,
        )
        return when (admission) {
            VpnAdmissionReason.BLOCK_BY_POLICY ->
                if (current != null && current.any { it in scope.blockedPackages } &&
                    installed.get() === scope) {
                    FlowQosClass.Blocked
                } else {
                    FlowQosClass.Denied
                }
            VpnAdmissionReason.ACCEPT_ALLOW -> FlowQosClass.Unmetered
            VpnAdmissionReason.ACCEPT_THROTTLE -> {
                if (scope.throttleRatesByUid[uid] != null &&
                    installedLimiter.get()?.hasLimit(uid) == true &&
                    installed.get() === scope) {
                    FlowQosClass.Limited(uid)
                } else {
                    FlowQosClass.Denied
                }
            }
            else -> FlowQosClass.Denied
        }
    }

    private fun resolveCurrentPackagesForUid(uid: Int): Set<String>? {
        val now = SystemClock.elapsedRealtime()
        synchronized(uidPackagesCache) {
            val cached = uidPackagesCache.get(uid)
            if (cached != null && cached.expiresAtElapsedMs >= now) {
                return cached.packages
            }
        }
        val fresh = try {
            context.packageManager.getPackagesForUid(uid)?.toSet()
        } catch (_: SecurityException) {
            null
        } catch (_: RuntimeException) {
            null
        }
        synchronized(uidPackagesCache) {
            uidPackagesCache.put(uid, CachedUidPackages(fresh, now + UID_PACKAGES_CACHE_TTL_MS))
        }
        return fresh
    }

    private fun clearUidPackagesCache() {
        synchronized(uidPackagesCache) {
            uidPackagesCache.evictAll()
        }
    }

    private fun address(version: Int, high: Long, low: Long): InetAddress? {
        if (version != IPV4_VERSION && version != IPV6_VERSION) return null
        val result = ByteArray(if (version == IPV4_VERSION) IPV4_ADDRESS_BYTES else IPV6_ADDRESS_BYTES)
        if (version == IPV4_VERSION) {
            putLong(result, 0, low, IPV4_ADDRESS_BYTES)
        } else {
            putLong(result, 0, high, IPV6_WORD_BYTES)
            putLong(result, IPV6_WORD_BYTES, low, IPV6_WORD_BYTES)
        }
        return runCatching { InetAddress.getByAddress(result) }.getOrNull()
    }

    private fun putLong(out: ByteArray, start: Int, value: Long, size: Int) {
        for (i in 0 until size) {
            out[start + i] = (value ushr ((size - i - 1) * BITS_PER_BYTE)).toByte()
        }
    }

    fun verifyRuntimeCapability(): Boolean {
        val packageCheck = try {
            val uid = android.os.Process.myUid()
            context.packageManager.getPackagesForUid(uid)?.isNotEmpty() == true
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
        val limiterProbe = UidBandwidthLimiter()
        val limiterReady = limiterProbe.configureUidBandwidthLimit(
            android.os.Process.myUid(), UidBandwidthLimiter.MIN_RATE
        )
        limiterProbe.clear()
        return packageCheck && ownerResolver.canResolveOwners() && limiterReady
    }

    private companion object {
        const val UID_PACKAGES_CACHE_SIZE = 512
        const val UID_PACKAGES_CACHE_TTL_MS = 2_000L
    }
}
