package com.thapp.gamebooster.privileged

import android.content.Context
import android.os.Build
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbConnectionTransport
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.core.content.edit

@Singleton
class AuthorizationManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val channels: ExecutionChannelManager,
) {
    private val refreshMutex = Mutex()
    private val mutableState = MutableStateFlow(initialUnknownState())
    val state: StateFlow<AuthorizationState> = mutableState.asStateFlow()
    private val prefs = context.getSharedPreferences("authorization_channel", Context.MODE_PRIVATE)

    fun preferredChannel(): AuthorizationChannelPolicy.PreferredChannel {
        val stored = prefs.getString(KEY_PREFERRED, null)
            ?: return AuthorizationChannelPolicy.PreferredChannel.AUTO
        val migrated = AuthorizationChannelPolicy.fromStoredValue(
            stored,
            legacyShellSupported = Build.VERSION.SDK_INT < Build.VERSION_CODES.R,
        )
        if (stored != migrated.name) prefs.edit { putString(KEY_PREFERRED, migrated.name) }
        return migrated
    }

    fun selectPreferredChannel(channel: AuthorizationChannelPolicy.PreferredChannel) {

        prefs.edit { putString(KEY_PREFERRED, channel.name) }

        mutableState.value = initialUnknownState()
    }

    fun recordExplicitRootVerification(verified: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_ROOT_CONSENT, verified) }
    }

    suspend fun refresh(probeRoot: Boolean = true): AuthorizationState = refreshMutex.withLock {
        val preferred = preferredChannel()
        val wasAutoRootAuthorized = prefs.getBoolean(KEY_AUTO_ROOT_CONSENT, false)
        val resolution = channels.resolveExecutionChannel(
            preferred = preferred,
            probeRoot = probeRoot,
            autoRootPreviouslyAuthorized = wasAutoRootAuthorized,
        )
        if (preferred == AuthorizationChannelPolicy.PreferredChannel.ROOT &&
            probeRoot
        ) {
            if (wasAutoRootAuthorized != resolution.rootReady) {
                prefs.edit { putBoolean(KEY_AUTO_ROOT_CONSENT, resolution.rootReady) }
            }
        } else if (preferred == AuthorizationChannelPolicy.PreferredChannel.AUTO &&
            wasAutoRootAuthorized && probeRoot && !resolution.rootReady
        ) {

            prefs.edit { putBoolean(KEY_AUTO_ROOT_CONSENT, false) }
        }

        val details = when (resolution.mode) {
            AuthorizationMode.ROOT_DIRECT ->
                context.getString(R.string.detection_auth_root_verified)
            AuthorizationMode.SHELL_LEGACY ->
                context.getString(R.string.detection_auth_shell_legacy_ready, resolution.shellPort)
            AuthorizationMode.SHELL_TLS ->
                context.getString(R.string.detection_auth_shell_tls_ready, resolution.shellPort)
            AuthorizationMode.NORMAL -> when (preferred) {
                AuthorizationChannelPolicy.PreferredChannel.ROOT ->
                    context.getString(R.string.detection_auth_root_unavailable)
                AuthorizationChannelPolicy.PreferredChannel.SHELL_TLS ->
                    context.getString(R.string.detection_auth_shell_tls_unavailable)
                AuthorizationChannelPolicy.PreferredChannel.SHELL_LEGACY ->
                    context.getString(R.string.detection_auth_shell_legacy_unavailable)
                AuthorizationChannelPolicy.PreferredChannel.AUTO ->
                    context.getString(R.string.detection_auth_no_privileged_channel)
                AuthorizationChannelPolicy.PreferredChannel.NORMAL ->
                    context.getString(R.string.detection_auth_normal_selected)
            }
            else -> context.getString(R.string.detection_auth_unverified)
        }

        AuthorizationState(
            mode = resolution.mode,
            isRootAvailable = resolution.rootReady,
            details = details,
            rootUid = resolution.rootEvidence?.uid,
            suBinaryPath = resolution.rootEvidence?.suBinaryPath,
            rootProbePerformed = resolution.rootEvidence != null,
            rootImplementation = resolution.rootEvidence?.implementation?.name,
            rootVersionEvidence = resolution.rootEvidence?.versionEvidence,
            isShellLegacyAvailable =
                resolution.shellReady && resolution.shellTransport == AdbConnectionTransport.LEGACY_RSA,
            isShellTlsAvailable =
                resolution.shellReady && resolution.shellTransport == AdbConnectionTransport.TLS,
            shellUid = if (resolution.shellReady) 2000 else null,
            shellPort = resolution.shellPort,
        ).also { mutableState.value = it }
    }

    fun currentState(): AuthorizationState = mutableState.value

    private fun initialUnknownState() = AuthorizationState(
        mode = AuthorizationMode.NORMAL,
        isRootAvailable = false,
        details = "Modo Normal hasta verificar Shell ADB o ROOT.",
    )

    private companion object {
        const val KEY_PREFERRED = "preferred_channel"
        const val KEY_AUTO_ROOT_CONSENT = "auto_root_consent_verified"
    }
}
