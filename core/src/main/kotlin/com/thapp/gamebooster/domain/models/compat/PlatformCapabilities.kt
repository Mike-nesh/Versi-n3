package com.thapp.gamebooster.domain.models.compat

data class PlatformCapabilities(
    val gameModeService: ProbeState,
    val ownGameMode: Int?,
    val adpfService: ProbeState,
    val preferredHintRateNanos: Long?,
    val thermalHeadroom: Float?,
    val thermalStatus: Int?,
    val privateDnsMode: String?,
    val freezerConfigured: String?,
    val nodes: List<NodeEvidence>,
    val channel: AuthorizationMode,
    val observedAtMillis: Long,
)
