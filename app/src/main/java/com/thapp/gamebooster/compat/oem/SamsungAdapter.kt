package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.R

import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SamsungAdapter @Inject constructor(
    private val genericAdapter: GenericOemAdapter,
) : OemAdapter {

    override val adapterId: String = "samsung"

    override val displayName: String get() = genericAdapter.text(R.string.brands_message_samsung_one_ui_adapter_11)

    override fun matches(deviceProfile: DeviceProfile): Boolean {
        val mfg = deviceProfile.manufacturer.lowercase()
        val brand = deviceProfile.brand.lowercase()
        return mfg.contains("samsung") || brand.contains("samsung")
    }

    override fun evaluate(
        deviceProfile: DeviceProfile,
        authorizationState: AuthorizationState,
    ): OemCompatibility {
        val base = genericAdapter.evaluate(deviceProfile, authorizationState)

        val samsungNotes = buildList {
            add(genericAdapter.text(R.string.brands_message_samsung_device_detected_1_s_12, deviceProfile.model))
            add(genericAdapter.text(R.string.brands_message_one_ui_game_and_display_policies_may_affect_the_active_13))
            add(genericAdapter.text(R.string.brands_message_game_mode_and_adpf_availability_depends_on_the_device_a_14))
            addAll(base.notes)
        }

        return base.copy(
            adapterId = adapterId,
            displayName = displayName,
            manufacturerMatched = true,
            notes = samsungNotes,
        )
    }
}
