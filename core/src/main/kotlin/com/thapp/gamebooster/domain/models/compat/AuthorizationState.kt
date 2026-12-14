package com.thapp.gamebooster.domain.models.compat

data class AuthorizationState(
    val mode: AuthorizationMode,
    val isRootAvailable: Boolean,
    val details: String,
    val rootUid: Int? = null,
    val suBinaryPath: String? = null,
    val rootProbePerformed: Boolean = false,
    val rootImplementation: String? = null,
    val rootVersionEvidence: String? = null,
    val isShellLegacyAvailable: Boolean = false,
    val isShellTlsAvailable: Boolean = false,
    val shellUid: Int? = null,
    val shellPort: Int? = null,
) {
    val isShellAvailable: Boolean
        get() = isShellLegacyAvailable || isShellTlsAvailable
}
