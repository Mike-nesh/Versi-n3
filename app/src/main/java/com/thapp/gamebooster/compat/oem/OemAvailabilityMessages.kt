package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.FeatureId
import com.thapp.gamebooster.domain.models.compat.FeatureSupport

internal fun GenericOemAdapter.defaultReason(
    featureId: FeatureId,
    support: FeatureSupport,
    authorizationState: AuthorizationState,
): String {
    return when (support) {
        FeatureSupport.SUPPORTED -> {
            if (authorizationState.isRootAvailable || authorizationState.isShellAvailable) {
                text(R.string.generic_message_enabled_through_1_s_3, authorizationState.mode.name)
            } else {
                text(R.string.generic_message_a_public_api_or_diagnostic_capability_is_available_4)
            }
        }

        FeatureSupport.REQUIRES_SHELL -> {
            text(R.string.generic_message_start_and_verify_adb_shell_or_root_6)
        }

        FeatureSupport.REQUIRES_ROOT -> {
            text(R.string.generic_message_this_feature_requires_verified_root_access_7)
        }

        FeatureSupport.OEM_ONLY -> {
            text(R.string.generic_message_grant_the_special_permission_in_permissions_8)
        }

        FeatureSupport.NOT_SUPPORTED -> {
            text(R.string.generic_message_android_does_not_expose_a_safe_method_for_this_feature_9)
        }

        FeatureSupport.UNVERIFIED -> {
            when (featureId) {
                FeatureId.SHELL_AUTHORIZATION -> text(R.string
                    .generic_message_adb_shell_not_connected_10)
                FeatureId.ROOT_AUTHORIZATION -> text(R.string.generic_message_root_is_unavailable_on_this_device_11)
                else -> text(R.string.generic_message_no_verified_method_is_available_in_the_current_mode_12)
            }
        }
    }
}

internal fun GenericOemAdapter.defaultVerificationMethod(
    featureId: FeatureId,
    support: FeatureSupport,
): String {
    return when (support) {
        FeatureSupport.SUPPORTED -> text(R.string.generic_message_system_api_or_active_privileged_channel_13)
        FeatureSupport.REQUIRES_SHELL -> text(R.string.generic_message_check_adb_shell_session_and_uid_14)
        FeatureSupport.REQUIRES_ROOT -> text(R.string.generic_message_verify_root_access_15)
        FeatureSupport.OEM_ONLY -> text(R.string.generic_message_check_special_permission_16)
        FeatureSupport.NOT_SUPPORTED -> text(R.string.generic_message_not_applicable_17)
        FeatureSupport.UNVERIFIED -> {
            when (featureId) {
                FeatureId.SHELL_AUTHORIZATION -> text(R.string
                    .generic_message_check_adb_pairing_tls_identity_and_uid_18)
                FeatureId.ROOT_AUTHORIZATION -> text(R.string.generic_message_check_the_su_binary_and_uid_0_19)
                else -> text(R.string.generic_message_verification_pending_20)
            }
        }
    }
}
