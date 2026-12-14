package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.result.OperationReport

private const val PROFILE_REFRESH_ULTRA_HZ = 120
private const val PROFILE_REFRESH_HIGH_HZ = 90
private const val PROFILE_REFRESH_NORMAL_HZ = 60

enum class ProfileGate { PRIVILEGED_CHANNEL, VIP }

data class ProfileStep(val number: Int, val value: String? = null, val gate: ProfileGate? = null)

private const val DND_PRIORITY_VALUE = "priority"
private const val CLOUDFLARE_DNS_VALUE = "cloudflare"

private fun refreshOperation(hz: Int): Int? = when (hz) {
    PROFILE_REFRESH_ULTRA_HZ -> OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE.legacyNumber
    PROFILE_REFRESH_HIGH_HZ -> OperationId.FORZAR_90HZ_EQUILIBRADO.legacyNumber
    PROFILE_REFRESH_NORMAL_HZ -> OperationId.FORZAR_60HZ_AHORRO_TERMICO.legacyNumber
    else -> null
}

private fun dnsOperation(dns: String): Int? = when {
    dns.contains("one.one.one.one") || dns.contains("cloudflare") || dns == "1.1.1.1" ->
        OperationId.DNS_PRIVADO_CLOUDFLARE_1_1_1_1.legacyNumber
    dns.contains("dns.google") || dns == "8.8.8.8" -> OperationId.DNS_PRIVADO_GOOGLE_8_8_8_8.legacyNumber
    dns.contains("quad9") || dns == "9.9.9.9" -> OperationId.DNS_PRIVADO_QUAD9_9_9_9_9.legacyNumber
    else -> null
}

internal suspend fun SessionTuningEngine.prepareSavedProfile(): OperationReport? {
    if (hasPendingTuningRestore()) {
        val restored = restore()
        if (!restored.wasVerified) return restored
    }
    inhibitedPackage = null
    return null
}

internal suspend fun SessionTuningEngine.savedProfilePlan(pkg: String): List<ProfileStep> {
    val profile = profiles.getProfile(pkg)
    return if (profile == null) {
        emptyList()
    } else {
        val gate = resolveProfileGate()
        buildList {
            if (profile.doNotDisturbEnabled) {
                add(ProfileStep(OperationId.AUTO_DND_AL_DETECTAR_JUEGO.legacyNumber, DND_PRIORITY_VALUE))
            }
            buildRefreshProfileStep(profile.preferredRefreshRateHz, gate)?.let(::add)
            buildDnsProfileStep(profile.preferredDns, gate)?.let(::add)
            add(
                ProfileStep(
                    OperationId.GAME_MODE_API_MODO_PERFORMANCE.legacyNumber,
                    profile.gameMode.systemValue.toString(),
                    gate,
                ),
            )
            if (gate == null || profile.preferredResolution != null || profile.targetFps != null) {
                add(ProfileStep(OperationId.GAME_INTERVENTION_DOWNSCALE_0_85_120_FPS.legacyNumber, null, gate))
            }
        }
    }
}

private fun SessionTuningEngine.resolveProfileGate(): ProfileGate? = when {
    !vip.isVipEffectiveForCurrentSession -> ProfileGate.VIP
    resolveEffectiveChannel() == AuthorizationMode.NORMAL -> ProfileGate.PRIVILEGED_CHANNEL
    else -> null
}

private fun buildRefreshProfileStep(hz: Float?, gate: ProfileGate?): ProfileStep? {
    val number = hz?.toInt()?.let(::refreshOperation) ?: return null
    val value = if (number == OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE.legacyNumber) {
        PROFILE_REFRESH_ULTRA_HZ.toString()
    } else {
        null
    }
    return ProfileStep(number, value, gate)
}

private fun buildDnsProfileStep(dns: String?, gate: ProfileGate?): ProfileStep? {
    val number = dns?.let(::dnsOperation) ?: return null
    val value = if (number == OperationId.DNS_PRIVADO_CLOUDFLARE_1_1_1_1.legacyNumber) {
        CLOUDFLARE_DNS_VALUE
    } else {
        null
    }
    return ProfileStep(number, value, gate)
}

internal suspend fun SessionTuningEngine.applySavedProfile(pkg: String, force: Boolean = false): List<OperationReport> {
    val restorationFailure = if ((force || sessionPackage() != pkg) && hasPendingTuningRestore()) {
        restore().takeUnless { it.wasVerified }
    } else {
        null
    }
    inhibitedPackage = null
    val profile = if (restorationFailure == null && (force || autoEnabled(pkg))) profiles.getProfile(pkg) else null
    return when {
        restorationFailure != null -> listOf(restorationFailure)
        profile == null -> emptyList()
        else -> executeSavedProfileSteps(pkg, profile)
    }
}

private suspend fun SessionTuningEngine.executeSavedProfileSteps(
    pkg: String,
    profile: com.thapp.gamebooster.session.profile.GameProfile,
): List<OperationReport> {
    val result = mutableListOf<OperationReport>()
    if (profile.doNotDisturbEnabled) result += applyCatalogAction(
        OperationId.AUTO_DND_AL_DETECTAR_JUEGO.legacyNumber, pkg
    )
    val privilegedAllowed = vip.isVipEffectiveForCurrentSession && resolveEffectiveChannel() != AuthorizationMode.NORMAL
    if (privilegedAllowed) {
        profile.preferredRefreshRateHz?.let { hz ->
            refreshOperation(hz.toInt())?.let { result += applyCatalogAction(it, pkg) }
        }
        profile.preferredDns?.let { dns ->
            dnsOperation(dns)?.let { result += applyCatalogAction(it, pkg) }
        }
        result += applyCatalogAction(
            OperationId.GAME_MODE_API_MODO_PERFORMANCE.legacyNumber,
            pkg,
            profile.gameMode.systemValue.toString(),
        )
        result += applyCatalogAction(OperationId.GAME_INTERVENTION_DOWNSCALE_0_85_120_FPS.legacyNumber, pkg)
        if (profile.gameMode.systemValue == 2) enableFixedPerformance(pkg)?.let { result += it }
    }
    return result
}

internal fun SessionTuningEngine.resolveEffectiveChannel(): AuthorizationMode = selectedMode
