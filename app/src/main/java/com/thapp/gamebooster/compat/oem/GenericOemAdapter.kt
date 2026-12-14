package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.R

import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.FeatureAvailability
import com.thapp.gamebooster.domain.models.compat.FeatureId
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import com.thapp.gamebooster.domain.models.compat.OemVerificationState

class GenericOemAdapter(private val resolveText: (Int, Array<out Any?>) -> String) : OemAdapter {
    internal fun text(@androidx.annotation.StringRes id: Int, vararg args: Any?): String = resolveText(id, args)

    override val adapterId: String = "generic"

    override val displayName: String get() = text(R.string.generic_message_generic_android_0)

    override fun matches(
        deviceProfile: DeviceProfile,
    ): Boolean {
        return true
    }

    override fun evaluate(
        deviceProfile: DeviceProfile,
        authorizationState: AuthorizationState,
    ): OemCompatibility {
        val hasPrivilege = authorizationState.isRootAvailable ||
                authorizationState.isShellAvailable

        val featureMap = FeatureId.entries.associateWith { featureId ->
            defaultAvailability(
                featureId = featureId,
                authorizationState = authorizationState,
            )
        }

        return OemCompatibility(
            adapterId = adapterId,
            displayName = displayName,
            manufacturerMatched = true,
            verificationState = if (hasPrivilege) {
                OemVerificationState.VERIFIED_PRIVILEGED_PATH
            } else {
                OemVerificationState.VERIFIED_PUBLIC_API
            },
            supportedFeatures = featureMap,
            notes = listOf(
                if (hasPrivilege) {
                    text(R.string.generic_message_privileged_channel_detected_1_s_each_setting_requires_c_1,
                        authorizationState.mode.name)
                } else {
                    text(R.string.generic_message_normal_mode_requires_adb_shell_or_root_2)
                },
            ),
        )
    }

    private fun defaultAvailability(
        featureId: FeatureId,
        authorizationState: AuthorizationState,
    ): FeatureAvailability {
        val support = when (featureId) {
            FeatureId.ADPF_OWN_APP, FeatureId.FREEZER_DETECTION, FeatureId.BYPASS_OEM_DETECTION ->
                FeatureSupport.UNVERIFIED
            FeatureId.DEVICE_PROFILE,
            FeatureId.OEM_ADAPTER,
            FeatureId.REAL_DISPLAY_MODE_DISCOVERY,
            FeatureId.THERMAL_HEADROOM_MONITOR,
            FeatureId.PING_MEASUREMENT,
            FeatureId.DISPLAY_REFRESH_PREFERENCE,
            FeatureId.GAME_MODE_OWN_APP_ONLY -> FeatureSupport.SUPPORTED

            FeatureId.OVERLAY_MONITOR,
            FeatureId.USAGE_ACCESS_GAME_DETECTION,
            FeatureId.DO_NOT_DISTURB -> FeatureSupport.OEM_ONLY

            FeatureId.GAME_MODE_OTHER_APP,
            FeatureId.FRAME_RATE_OTHER_APP,
            FeatureId.CPU_GOVERNOR_CONTROL,
            FeatureId.GPU_PROFILE_CONTROL,
            FeatureId.ZRAM_CONTROL,
            FeatureId.IO_SCHEDULER_CONTROL -> if (authorizationState.isRootAvailable) FeatureSupport
                .UNVERIFIED else FeatureSupport.REQUIRES_ROOT

            FeatureId.PRIVATE_DNS_CONTROL,
            FeatureId.APP_NETWORK_CONTROL,
            FeatureId.SHADER_CACHE_CLEANUP,
            FeatureId.EMERGENCY_BOOT_ROLLBACK -> {
                privilegedSupport(authorizationState)
            }

            FeatureId.SHELL_AUTHORIZATION -> {
                when {
                    authorizationState.isShellAvailable ->
                        FeatureSupport.SUPPORTED
                    else ->
                        FeatureSupport.UNVERIFIED
                }
            }

            FeatureId.ROOT_AUTHORIZATION -> {
                if (authorizationState.isRootAvailable) {
                    FeatureSupport.SUPPORTED
                } else {
                    FeatureSupport.UNVERIFIED
                }
            }
        }

        return FeatureAvailability(
            featureId = featureId,
            support = support,
            reason = defaultReason(
                featureId = featureId,
                support = support,
                authorizationState = authorizationState,
            ),
            verificationMethod = defaultVerificationMethod(
                featureId = featureId,
                support = support,
            ),
            canBeRechecked = true,
        )
    }

    private fun privilegedSupport(
        authorizationState: AuthorizationState,
    ): FeatureSupport {
        return when {
            authorizationState.isRootAvailable -> FeatureSupport.SUPPORTED
            authorizationState.isShellAvailable ->
                FeatureSupport.SUPPORTED
            else -> FeatureSupport.REQUIRES_SHELL
        }
    }
}
