package com.thapp.gamebooster.compat.report

import com.thapp.gamebooster.infrastructure.compat.detector.DisplayCapabilities
import com.thapp.gamebooster.infrastructure.compat.detector.KernelLockStatus
import com.thapp.gamebooster.infrastructure.compat.detector.KernelNodesStatus
import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.domain.models.compat.OemCompatibility

data class CompatibilityReport(
    val generatedAtMillis: Long,
    val deviceProfile: DeviceProfile,
    val authorizationState: AuthorizationState,
    val oemCompatibility: OemCompatibility,
    val displayCapabilities: DisplayCapabilities,
    val kernelNodesStatus: KernelNodesStatus,
    val kernelLockStatus: KernelLockStatus,
    val networkBackend: com.thapp.gamebooster.domain.models.compat.NetworkBackendStatus? = null,
) {
    val supportedFeatureCount: Int
        get() = oemCompatibility.supportedFeatures.values.count { availability ->
            availability.support == FeatureSupport.SUPPORTED
        }

    val totalFeatureCount: Int
        get() = oemCompatibility.supportedFeatures.size
}
