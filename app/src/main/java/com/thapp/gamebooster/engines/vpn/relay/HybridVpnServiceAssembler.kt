package com.thapp.gamebooster.engines.vpn.relay

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.DnsDomainRules
import com.thapp.gamebooster.core.net.VpnHybridPreflight
import com.thapp.gamebooster.core.net.VpnTransportReadiness
import com.thapp.gamebooster.engines.vpn.dns.DnsPrivacyPolicyRepository
import com.thapp.gamebooster.engines.vpn.policy.VpnForwardingPolicyVerifier
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class HybridVpnServiceAssembler(
    private val verifier: VpnForwardingPolicyVerifier,
    private val dnsPolicies: DnsPrivacyPolicyRepository,
) {
    class Session internal constructor(
        val tunnel: ParcelFileDescriptor,
        val runtime: HybridVpnSessionRuntime,
        val capturedPackages: Set<String>,
        val blockedPackages: Set<String>,
        val throttledUidCount: Int,
    ) : Closeable {
        override fun close() {
            try {
                runtime.close()
            } finally {
                runCatching { tunnel.close() }
            }
        }
    }

    sealed interface Result {
        data class Started(val session: Session) : Result
        data class Rejected(val reason: String) : Result
    }

    @Suppress("LongParameterList", "LongMethod", "ReturnCount")
    suspend fun establishAndStart(
        service: VpnService,
        createBuilder: () -> VpnService.Builder,
        sessionLabel: String,
        configuredMtu: Int,
        expectedIpv4Address: String,
        expectedIpv6Address: String,
        readiness: () -> VpnTransportReadiness,
        onFatal: (IOException) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        if (configuredMtu !in 1280..1500) {
            return@withContext Result.Rejected(service.getString(R.string.vpn_hybrid_err_mtu_range))
        }
        if (VpnService.prepare(service) != null || !certifiedPreflight(readiness)) {
            return@withContext Result.Rejected(
                service.getString(R.string.vpn_hybrid_err_auth_or_transport),
            )
        }
        val v4 = runCatching { InetAddress.getByName(expectedIpv4Address).address }.getOrNull()
        val v6 = runCatching { InetAddress.getByName(expectedIpv6Address).address }.getOrNull()
        if (v4?.size != 4 || v6?.size != 16) {
            return@withContext Result.Rejected(service.getString(R.string.vpn_hybrid_err_tun_addresses))
        }
        val underlayDns = currentPhysicalDns(service)
            ?: return@withContext Result.Rejected(
                service.getString(R.string.vpn_hybrid_err_no_validated_dns),
            )
        val dnsRules = try {
            dnsPolicies.readDnsDomainRules()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withContext Result.Rejected(service.getString(R.string.vpn_hybrid_err_dns_policy_read))
        }

        launchAttempt(
            service = service,
            createBuilder = createBuilder,
            sessionLabel = sessionLabel,
            configuredMtu = configuredMtu,
            expectedIpv4Address = expectedIpv4Address,
            expectedIpv6Address = expectedIpv6Address,
            v4 = v4,
            v6 = v6,
            underlayDns = underlayDns,
            dnsRules = dnsRules,
            readiness = readiness,
            onFatal = onFatal,
        )
    }

    @Suppress("LongParameterList", "ReturnCount")
    private suspend fun launchAttempt(
        service: VpnService,
        createBuilder: () -> VpnService.Builder,
        sessionLabel: String,
        configuredMtu: Int,
        expectedIpv4Address: String,
        expectedIpv6Address: String,
        v4: ByteArray,
        v6: ByteArray,
        underlayDns: Pair<Long, List<InetAddress>>,
        dnsRules: DnsDomainRules,
        readiness: () -> VpnTransportReadiness,
        onFatal: (IOException) -> Unit,
    ): Result {
        val scope = runCatching {
            verifier.prepareMixedScope()
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            null
        } ?: return Result.Rejected(service.getString(R.string.vpn_hybrid_err_no_verified_policy))

        if (VpnService.prepare(service) != null || !certifiedPreflight(readiness)) {
            verifier.revokeForwardingApproval()
            return Result.Rejected(service.getString(R.string.vpn_hybrid_err_revoked))
        }

        val fd = establishTunFd(
            createBuilder = createBuilder,
            sessionLabel = sessionLabel,
            configuredMtu = configuredMtu,
            expectedIpv4Address = expectedIpv4Address,
            expectedIpv6Address = expectedIpv6Address,
            underlayDns = underlayDns.second,
            capturedPackages = scope.capturedPackages,
        )
        if (fd == null) {
            verifier.revokeForwardingApproval()
            return Result.Rejected(service.getString(R.string.vpn_hybrid_err_establish_failed))
        }

        val config = HybridVpnSessionRuntime.SessionConfig(
            configuredMtu = configuredMtu,
            expectedIpv4Address = v4,
            expectedIpv6Address = v6,
            appliedPackages = scope.capturedPackages,
            scope = scope,
            dnsRules = dnsRules,
            dnsPolicyUpdates = dnsPolicies.policies,
            preferredNetworkHandle = underlayDns.first,
        )
        val runtime = startVerifiedRuntime(service, fd, config, readiness, onFatal)
            ?: return Result.Rejected(service.getString(R.string.vpn_hybrid_err_runtime_start_failed))

        return Result.Started(
            Session(fd, runtime, scope.capturedPackages, scope.blockedPackages, scope.throttleRatesByUid.size),
        )
    }

    @Suppress("LongParameterList")
    private fun establishTunFd(
        createBuilder: () -> VpnService.Builder,
        sessionLabel: String,
        configuredMtu: Int,
        expectedIpv4Address: String,
        expectedIpv6Address: String,
        underlayDns: List<InetAddress>,
        capturedPackages: Set<String>,
    ): ParcelFileDescriptor? = runCatching {
        val builder = createBuilder()
            .setSession(sessionLabel)
            .setMtu(configuredMtu)
            .addAddress(expectedIpv4Address, 30)
            .addAddress(expectedIpv6Address, 128)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .setBlocking(true)
        underlayDns.forEach { builder.addDnsServer(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        val addedCount = capturedPackages.sorted().count { pkg ->
            runCatching { builder.addAllowedApplication(pkg) }.isSuccess
        }
        if (addedCount == capturedPackages.size) builder.establish() else null
    }.getOrNull()

    @Suppress("LongParameterList")
    private suspend fun startVerifiedRuntime(
        service: VpnService,
        fd: ParcelFileDescriptor,
        config: HybridVpnSessionRuntime.SessionConfig,
        readiness: () -> VpnTransportReadiness,
        onFatal: (IOException) -> Unit,
    ): HybridVpnSessionRuntime? {
        val runtime = runCatching {
            HybridVpnSessionRuntime(
                service = service,
                tun = fd,
                config = config,
                verifier = verifier,
                readiness = {
                    VpnHybridPreflight.afterInstalledAllowlist(
                        evidence = readiness(),
                        verifiedScope = verifier.currentMutationRevisionMatches(config.scope),
                        exactAllowedPackages = true,
                    )
                },
                onFatal = onFatal,
            )
        }.getOrNull()
        val ready = try {
            runtime != null && runtime.start() &&
                runtime.readHybridSessionState().underlayNetworkHandle != null
        } catch (cancelled: CancellationException) {
            runtime?.close()
            runCatching { fd.close() }
            verifier.revokeForwardingApproval()
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!ready) {
            runtime?.close()
            runCatching { fd.close() }
            verifier.revokeForwardingApproval()
            return null
        }
        return runtime
    }

    private fun currentPhysicalDns(service: VpnService): Pair<Long, List<InetAddress>>? {
        val cm = service.getSystemService(ConnectivityManager::class.java) ?: return null
        val candidates = buildList {
            cm.activeNetwork?.let(::add)
            @Suppress("DEPRECATION")
            cm.allNetworks.forEach { if (it !in this) add(it) }
        }
        val selected = candidates.firstOrNull { network ->
            isUsablePhysicalNetwork(cm, network, requireValidated = true)
        } ?: candidates.firstOrNull { network ->
            isUsablePhysicalNetwork(cm, network, requireValidated = false)
        } ?: return null
        val links = cm.getLinkProperties(selected)
        val servers = links?.dnsServers?.asSequence()
            ?.filter {
                !it.isAnyLocalAddress && !it.isMulticastAddress &&
                    !it.isLoopbackAddress && !it.isLinkLocalAddress
            }
            ?.distinct()
            ?.take(MAX_DNS_SERVERS)
            ?.toList()
            .orEmpty()
        val effectiveDns = servers.ifEmpty {
            listOf(
                InetAddress.getByAddress(FALLBACK_DNS_PRIMARY),
                InetAddress.getByAddress(FALLBACK_DNS_SECONDARY),
            )
        }
        return selected.networkHandle to effectiveDns
    }

    private fun isUsablePhysicalNetwork(
        cm: ConnectivityManager,
        network: android.net.Network,
        requireValidated: Boolean,
    ): Boolean {
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (!requireValidated || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun certifiedPreflight(readiness: () -> VpnTransportReadiness): Boolean = runCatching {
        VpnHybridPreflight.mayCreateTun(readiness())
    }.getOrDefault(false)

    private companion object {
        const val MAX_DNS_SERVERS = 4
        const val CLOUDFLARE_OCTET = 1.toByte()
        const val GOOGLE_OCTET = 8.toByte()
        val FALLBACK_DNS_PRIMARY = byteArrayOf(
            CLOUDFLARE_OCTET, CLOUDFLARE_OCTET, CLOUDFLARE_OCTET, CLOUDFLARE_OCTET,
        )
        val FALLBACK_DNS_SECONDARY = byteArrayOf(
            GOOGLE_OCTET, GOOGLE_OCTET, GOOGLE_OCTET, GOOGLE_OCTET,
        )
    }
}
