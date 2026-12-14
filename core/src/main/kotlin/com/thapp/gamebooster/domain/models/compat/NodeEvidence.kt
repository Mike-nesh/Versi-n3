package com.thapp.gamebooster.domain.models.compat

data class NodeEvidence(
    val path: String,
    val presence: NodePresence,
    val value: String?,
    val writable: Boolean?,
    val channel: AuthorizationMode,
)
