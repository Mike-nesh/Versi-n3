package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.R

import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import com.thapp.gamebooster.domain.models.compat.OemVerificationState
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PixelAdapter @Inject constructor(
    private val genericAdapter: GenericOemAdapter,
) : OemAdapter {

    override val adapterId: String = "pixel"

    override val displayName: String get() = genericAdapter.text(R.string.brands_message_google_pixel_aosp_pixel_ui_0)

    override fun matches(deviceProfile: DeviceProfile): Boolean {
        val mfg = deviceProfile.manufacturer.lowercase()
        val brand = deviceProfile.brand.lowercase()
        val model = deviceProfile.model.lowercase()
        return mfg.contains("google") || brand.contains("google") || model.contains("pixel")
    }

    override fun evaluate(
        deviceProfile: DeviceProfile,
        authorizationState: AuthorizationState,
    ): OemCompatibility {
        val base = genericAdapter.evaluate(deviceProfile, authorizationState)

        val hasPrivilege = authorizationState.isRootAvailable || authorizationState.isShellAvailable

        val pixelNotes = buildList {
            add(genericAdapter.text(R.string.brands_message_google_pixel_detected_1_s_1, deviceProfile.model))
            add(genericAdapter.text(R.string.brands_message_thermal_headroom_adpf_and_game_mode_support_must_be_che_2))
            addAll(base.notes)
        }

        return base.copy(
            adapterId = adapterId,
            displayName = displayName,
            manufacturerMatched = true,
            verificationState = if (hasPrivilege) {
                OemVerificationState.VERIFIED_PRIVILEGED_PATH
            } else {
                OemVerificationState.VERIFIED_PUBLIC_API
            },
            notes = pixelNotes,
        )
    }
}
