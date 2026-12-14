package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.OemCompatibility

interface OemAdapter {
    val adapterId: String
    val displayName: String

    fun matches(
        deviceProfile: DeviceProfile,
    ): Boolean

    fun evaluate(
        deviceProfile: DeviceProfile,
        authorizationState: AuthorizationState,
    ): OemCompatibility
}
