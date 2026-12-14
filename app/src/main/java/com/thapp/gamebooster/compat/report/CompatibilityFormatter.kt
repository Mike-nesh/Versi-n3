package com.thapp.gamebooster.compat.report

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.FeatureId
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import com.thapp.gamebooster.domain.models.compat.OemVerificationState
import com.thapp.gamebooster.R
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

class CompatibilityFormatter(private val context: android.content.Context) {

    fun deviceName(profile: DeviceProfile): String {
        return listOf(profile.manufacturer, profile.model)
            .filter { value -> value.isNotBlank() && value != "Unknown" }
            .distinct()
            .joinToString(separator = " ")
            .ifBlank { context.getString(R.string.common_unavailable) }
    }

    fun androidVersion(profile: DeviceProfile): String {
        val release = profile.androidRelease
            .takeUnless { it.isBlank() || it == "Unknown" }
            ?: context.getString(R.string.common_unavailable)

        return "$release (API ${profile.sdkInt})"
    }

    fun supportedAbis(profile: DeviceProfile): String {
        return profile.supportedAbis
            .filter { abi -> abi.isNotBlank() }
            .joinToString(separator = ", ")
            .ifBlank { context.getString(R.string.common_unavailable) }
    }

    fun totalMemory(profile: DeviceProfile): String {
        return profile.totalMemoryBytes
            ?.takeIf { bytes -> bytes > 0L }
            ?.let(::formatBytes)
            ?: context.getString(R.string.common_unavailable)
    }

    fun kernelVersion(profile: DeviceProfile): String {
        return profile.kernelVersion
            ?.takeIf { version -> version.isNotBlank() }
            ?: context.getString(R.string.common_unavailable)
    }

    fun gpuRenderer(profile: DeviceProfile): String {
        return profile.gpuRenderer
            ?.takeIf { renderer -> renderer.isNotBlank() }
            ?: context.getString(R.string.common_unavailable)
    }

    fun socName(profile: DeviceProfile): String {
        return profile.socName
            ?.takeIf { soc -> soc.isNotBlank() }
            ?: context.getString(R.string.common_unavailable)
    }

    fun romName(profile: DeviceProfile): String {
        return profile.romName
            ?.takeIf { rom -> rom.isNotBlank() }
            ?: context.getString(R.string.common_unavailable)
    }

    fun lowRamDevice(profile: DeviceProfile): String {
        return if (profile.isLowRamDevice) context.getString(R.string.common_yes) else context.getString(R
            .string.common_no)
    }

    fun authorizationMode(mode: AuthorizationMode): String {
        return when (mode) {
            AuthorizationMode.NORMAL -> context.getString(R.string.diagnostic_normal)
            AuthorizationMode.SHELL_LEGACY -> context.getString(R.string.diagnostic_shell_legacy_verified)
            AuthorizationMode.SHELL_TLS -> context.getString(R.string.diagnostic_shell_tls_verified)
            AuthorizationMode.ROOT_DIRECT -> context.getString(R.string.diagnostic_direct_root)
            AuthorizationMode.UNAVAILABLE -> context.getString(R.string.common_unavailable)
        }
    }

    fun oemVerificationState(oemCompatibility: OemCompatibility): String {
        return when (oemCompatibility.verificationState) {
            OemVerificationState.VERIFIED_PUBLIC_API ->
                context.getString(R.string.diagnostic_public_verified)

            OemVerificationState.VERIFIED_PRIVILEGED_PATH ->
                context.getString(R.string.diagnostic_privileged_verified)

            OemVerificationState.UNVERIFIED ->
                context.getString(R.string.diagnostic_unverified)

            OemVerificationState.NOT_APPLICABLE ->
                context.getString(R.string.diagnostic_not_applicable)
        }
    }

    fun featureName(featureId: FeatureId): String {
        return when (featureId) {
            FeatureId.ADPF_OWN_APP -> context.getString(R.string.platform_adpf_title)
            FeatureId.FREEZER_DETECTION -> context.getString(R.string.platform_freezer_title)
            FeatureId.BYPASS_OEM_DETECTION -> context.getString(R.string.platform_oem_title)
            FeatureId.DEVICE_PROFILE -> context.getString(R.string.diagnostic_device_profile)
            FeatureId.OEM_ADAPTER -> context.getString(R.string.diagnostic_oem_adapter)
            FeatureId.OVERLAY_MONITOR -> context.getString(R.string.diagnostic_overlay)
            FeatureId.USAGE_ACCESS_GAME_DETECTION -> context.getString(R.string.diagnostic_game_detection)
            FeatureId.DO_NOT_DISTURB -> context.getString(R.string.diagnostic_dnd)
            FeatureId.REAL_DISPLAY_MODE_DISCOVERY -> context.getString(R.string.diagnostic_display_modes)
            FeatureId.DISPLAY_REFRESH_PREFERENCE -> context.getString(R.string.diagnostic_refresh)
            FeatureId.THERMAL_HEADROOM_MONITOR -> context.getString(R.string.diagnostic_thermal)
            FeatureId.GAME_MODE_OWN_APP_ONLY -> context.getString(R.string.diagnostic_own_game_mode)
            FeatureId.GAME_MODE_OTHER_APP -> context.getString(R.string.diagnostic_other_game_mode)
            FeatureId.FRAME_RATE_OTHER_APP -> context.getString(R.string.diagnostic_other_frame_rate)
            FeatureId.PING_MEASUREMENT -> context.getString(R.string.diagnostic_ping)
            FeatureId.SHELL_AUTHORIZATION -> context.getString(R.string.diagnostic_shell_authorization)
            FeatureId.ROOT_AUTHORIZATION -> context.getString(R.string.diagnostic_root_auth)
            FeatureId.CPU_GOVERNOR_CONTROL -> context.getString(R.string.diagnostic_cpu_governor)
            FeatureId.GPU_PROFILE_CONTROL -> context.getString(R.string.diagnostic_gpu_profile)
            FeatureId.ZRAM_CONTROL -> context.getString(R.string.diagnostic_zram)
            FeatureId.IO_SCHEDULER_CONTROL -> context.getString(R.string.diagnostic_io)
            FeatureId.PRIVATE_DNS_CONTROL -> context.getString(R.string.diagnostic_dns)
            FeatureId.APP_NETWORK_CONTROL -> context.getString(R.string.diagnostic_app_network)
            FeatureId.SHADER_CACHE_CLEANUP -> context.getString(R.string.diagnostic_shader)
            FeatureId.EMERGENCY_BOOT_ROLLBACK -> context.getString(R.string.diagnostic_boot_restore)
        }
    }

    fun featureSupport(support: FeatureSupport): String {
        return when (support) {
            FeatureSupport.SUPPORTED -> context.getString(R.string.diagnostic_supported)
            FeatureSupport.REQUIRES_SHELL -> context.getString(R.string.diagnostic_requires_shell)
            FeatureSupport.REQUIRES_ROOT -> context.getString(R.string.diagnostic_requires_root)
            FeatureSupport.OEM_ONLY -> context.getString(R.string.diagnostic_oem_permission)
            FeatureSupport.NOT_SUPPORTED -> context.getString(R.string.diagnostic_unsupported)
            FeatureSupport.UNVERIFIED -> context.getString(R.string.diagnostic_unverified)
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"

        val unitIndex = (ln(bytes.toDouble()) / ln(1024.0)).toInt()
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val safeUnitIndex = unitIndex.coerceIn(
            minimumValue = 0,
            maximumValue = units.lastIndex,
        )
        val value = bytes / 1024.0.pow(safeUnitIndex.toDouble())

        return String.format(
            Locale.getDefault(),
            "%.1f %s",
            value,
            units[safeUnitIndex],
        )
    }
}
