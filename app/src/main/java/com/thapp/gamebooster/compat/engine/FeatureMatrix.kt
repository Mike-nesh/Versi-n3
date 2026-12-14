package com.thapp.gamebooster.compat.engine

import com.thapp.gamebooster.engines.dnd.hasNotificationPolicyAccess
import com.thapp.gamebooster.session.detection.hasUsageAccess
import com.thapp.gamebooster.R

import android.content.Context
import android.provider.Settings
import com.thapp.gamebooster.infrastructure.compat.detector.DisplayCapabilities
import com.thapp.gamebooster.infrastructure.compat.detector.KernelLockStatus
import com.thapp.gamebooster.infrastructure.compat.detector.KernelNodesStatus
import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.FeatureAvailability
import com.thapp.gamebooster.domain.models.compat.FeatureId
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FeatureMatrix @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun buildMatrix(
        baseFeatures: Map<FeatureId, FeatureAvailability>,
        authorizationState: AuthorizationState,
        displayCapabilities: DisplayCapabilities,
        kernelNodes: KernelNodesStatus,
        kernelLocks: KernelLockStatus,
    ): Map<FeatureId, FeatureAvailability> {
        val result = baseFeatures.toMutableMap()

        val overlayGranted = Settings.canDrawOverlays(context)
        result[FeatureId.OVERLAY_MONITOR] = FeatureAvailability(
            featureId = FeatureId.OVERLAY_MONITOR,
            support = if (overlayGranted) FeatureSupport.SUPPORTED else FeatureSupport.OEM_ONLY,
            reason = if (overlayGranted) {
                context.getString(R.string.matrix_message_permission_to_display_over_other_apps_is_granted_0)
            } else {
                context.getString(R.string.matrix_message_grant_display_over_other_apps_in_permissions_1)
            },
            verificationMethod = context.getString(R.string.matrix_message_settings_candrawoverlays_context_2),
            canBeRechecked = true,
        )

        val usageGranted = context.hasUsageAccess()
        result[FeatureId.USAGE_ACCESS_GAME_DETECTION] = FeatureAvailability(
            featureId = FeatureId.USAGE_ACCESS_GAME_DETECTION,
            support = if (usageGranted) FeatureSupport.SUPPORTED else FeatureSupport.OEM_ONLY,
            reason = if (usageGranted) {
                context.getString(R.string.matrix_message_usage_access_is_granted_for_detecting_the_foreground_ga_3)
            } else {
                context.getString(R.string.matrix_message_grant_usage_access_in_permissions_4)
            },
            verificationMethod = context.getString(R.string.matrix_message_appopsmanager_opstr_get_usage_stats_5),
            canBeRechecked = true,
        )

        val dndGranted = context.hasNotificationPolicyAccess()
        result[FeatureId.DO_NOT_DISTURB] = FeatureAvailability(
            featureId = FeatureId.DO_NOT_DISTURB,
            support = if (dndGranted) FeatureSupport.SUPPORTED else FeatureSupport.OEM_ONLY,
            reason = if (dndGranted) {
                context.getString(R.string.matrix_message_do_not_disturb_policy_access_is_granted_6)
            } else {
                context.getString(R.string.matrix_message_grant_do_not_disturb_access_in_permissions_7)
            },
            verificationMethod = context.getString(R.string
                .matrix_message_notificationmanager_isnotificationpolicyaccessgranted_8),
            canBeRechecked = true,
        )

        result[FeatureId.REAL_DISPLAY_MODE_DISCOVERY] = FeatureAvailability(
            featureId = FeatureId.REAL_DISPLAY_MODE_DISCOVERY,
            support = if (displayCapabilities.readable) {
                FeatureSupport.SUPPORTED
            } else {
                FeatureSupport.UNVERIFIED
            },
            reason = if (displayCapabilities.readable) {
                context.getString(R.string.matrix_message_current_resolution_1_s_at_2_s_hz_maximum_3_s_hz_9,
                    displayCapabilities.currentResolution, (displayCapabilities.currentRefreshRateHz).toString(
                    ), (displayCapabilities.maxRefreshRateHz).toString())
            } else {
                context.getString(R.string.matrix_message_displaymanager_returned_no_display_modes_10)
            },
            verificationMethod = context.getString(R.string
                .matrix_message_displaymanager_getdisplay_default_display_supportedmode_11),
            canBeRechecked = true,
        )

        if (!kernelNodes.hasZramNode) {
            result[FeatureId.ZRAM_CONTROL] = FeatureAvailability(
                featureId = FeatureId.ZRAM_CONTROL,
                support = FeatureSupport.UNVERIFIED,
                reason = context.getString(R.string.compat_gate_unknown),
                verificationMethod = context.getString(R.string.matrix_message_check_sys_block_zram0_13),
                canBeRechecked = true,
            )
        } else if (!authorizationState.isRootAvailable) {
            result[FeatureId.ZRAM_CONTROL] = FeatureAvailability(
                featureId = FeatureId.ZRAM_CONTROL,
                support = FeatureSupport.REQUIRES_ROOT,
                reason = context.getString(R.string
                    .matrix_message_changing_zram_disksize_comp_algorithm_in_sys_block_zram_14),
                verificationMethod = kernelLocks.summary,
                canBeRechecked = true,
            )
        }

        if (!kernelNodes.hasCpuFreqGovernorNode) {
            result[FeatureId.CPU_GOVERNOR_CONTROL] = FeatureAvailability(
                featureId = FeatureId.CPU_GOVERNOR_CONTROL,
                support = FeatureSupport.UNVERIFIED,
                reason = context.getString(R.string.compat_gate_unknown),
                verificationMethod = context.getString(R.string
                    .matrix_message_check_sys_devices_system_cpu_cpu0_cpufreq_16),
                canBeRechecked = true,
            )
        } else if (!authorizationState.isRootAvailable) {
            result[FeatureId.CPU_GOVERNOR_CONTROL] = FeatureAvailability(
                featureId = FeatureId.CPU_GOVERNOR_CONTROL,
                support = FeatureSupport.REQUIRES_ROOT,
                reason = context.getString(R.string.matrix_message_changing_the_cpu_governor_requires_root_access_17),
                verificationMethod = kernelLocks.summary,
                canBeRechecked = true,
            )
        }

        if (!kernelNodes.hasBlockSchedulerNode) {
            result[FeatureId.IO_SCHEDULER_CONTROL] = FeatureAvailability(
                featureId = FeatureId.IO_SCHEDULER_CONTROL,
                support = FeatureSupport.UNVERIFIED,
                reason = context.getString(R.string.compat_gate_unknown),
                verificationMethod = context.getString(R.string.matrix_message_check_nodes_under_sys_block_19),
                canBeRechecked = true,
            )
        } else if (!authorizationState.isRootAvailable) {
            result[FeatureId.IO_SCHEDULER_CONTROL] = FeatureAvailability(
                featureId = FeatureId.IO_SCHEDULER_CONTROL,
                support = FeatureSupport.REQUIRES_ROOT,
                reason = context.getString(R.string
                    .matrix_message_writing_to_sys_block_queue_scheduler_requires_root_acce_20),
                verificationMethod = kernelLocks.summary,
                canBeRechecked = true,
            )
        }

        result[FeatureId.GPU_PROFILE_CONTROL] = FeatureAvailability(
            featureId = FeatureId.GPU_PROFILE_CONTROL,
            support = if (authorizationState.isRootAvailable) FeatureSupport.UNVERIFIED else FeatureSupport
                .REQUIRES_ROOT,
            reason = context.getString(R.string
                .matrix_message_gpu_tuning_requires_root_and_a_check_of_devfreq_and_ava_21),
            verificationMethod = context.getString(R.string
                .matrix_message_each_setting_requires_readback_after_a_compatible_opera_22),
            canBeRechecked = true,
        )

        result[FeatureId.IO_SCHEDULER_CONTROL] = FeatureAvailability(
            featureId = FeatureId.IO_SCHEDULER_CONTROL,
            support = FeatureSupport.NOT_SUPPORTED,
            reason = context.getString(R.string
                .matrix_message_this_legacy_operation_lacks_a_persistent_transaction_fo_23),
            verificationMethod = context.getString(R.string
                .matrix_message_excluded_from_the_active_catalog_status_queries_remain_24),
            canBeRechecked = true,
        )
        result[FeatureId.APP_NETWORK_CONTROL] = FeatureAvailability(
            featureId = FeatureId.APP_NETWORK_CONTROL,
            support = FeatureSupport.SUPPORTED,
            reason = context.getString(R.string.vpn_hybrid_launch_ready),
            verificationMethod = "VpnService + HybridVpnSessionRuntime (API 24-37)",
            canBeRechecked = true,
        )
        return result
    }
}
