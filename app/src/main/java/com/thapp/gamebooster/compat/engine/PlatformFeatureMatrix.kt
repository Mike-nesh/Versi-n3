package com.thapp.gamebooster.compat.engine

import android.content.Context
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.FeatureAvailability
import com.thapp.gamebooster.domain.models.compat.FeatureId
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.domain.models.compat.PlatformCapabilities
import com.thapp.gamebooster.domain.models.compat.ProbeState

internal fun refinePlatformFeatures(
    context: Context,
    base: Map<FeatureId, FeatureAvailability>,
    capabilities: PlatformCapabilities,
): Map<FeatureId, FeatureAvailability> = base.toMutableMap().apply {
    fun record(id: FeatureId, observed: Boolean, reason: String) {
        put(id, FeatureAvailability(id, if (observed) FeatureSupport.SUPPORTED else FeatureSupport.UNVERIFIED,
            reason, context.getString(R.string.platform_scope, capabilities.channel.name), true))
    }
    record(FeatureId.GAME_MODE_OWN_APP_ONLY, capabilities.gameModeService == ProbeState.OBSERVED,
        context.getString(R.string.platform_game, capabilities.ownGameMode ?: context.getString(R.string
            .topology_unknown)))
    record(FeatureId.THERMAL_HEADROOM_MONITOR, capabilities.thermalHeadroom?.isFinite() == true,
        context.getString(R.string.platform_thermal, capabilities.thermalHeadroom ?: context.getString(R.string
            .topology_unknown),
            capabilities.thermalStatus ?: context.getString(R.string.topology_unknown)))
    record(FeatureId.ADPF_OWN_APP, capabilities.adpfService == ProbeState.OBSERVED,
        context.getString(R.string.platform_adpf, capabilities.preferredHintRateNanos ?: context.getString(R
            .string.topology_unknown)))

    record(FeatureId.FREEZER_DETECTION, false, context.getString(R.string.platform_dns_freezer,
        capabilities.privateDnsMode ?: context.getString(R.string.topology_unknown),
        capabilities.freezerConfigured ?: context.getString(R.string.topology_unknown)))
    record(FeatureId.BYPASS_OEM_DETECTION, false, context.getString(R.string.platform_candidates))
}
