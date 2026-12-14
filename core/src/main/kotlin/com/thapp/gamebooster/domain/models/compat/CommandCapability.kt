package com.thapp.gamebooster.domain.models.compat

data class CommandCapability(
    val state: ProbeState = ProbeState.UNVERIFIED,
    val advertisedFirewallOptions: List<String> = emptyList(),
)
