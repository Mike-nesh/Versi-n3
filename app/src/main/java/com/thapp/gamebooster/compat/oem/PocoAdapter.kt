package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.R

import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PocoAdapter @Inject constructor(
    private val genericAdapter: GenericOemAdapter,
) : OemAdapter {

    override val adapterId: String = "poco"

    override val displayName: String get() = genericAdapter.text(R.string.brands_message_poco_hyperos_miui_for_poco_3)

    override fun matches(deviceProfile: DeviceProfile): Boolean {
        val brand = deviceProfile.brand.lowercase()
        val model = deviceProfile.model.lowercase()
        return brand.contains("poco") || model.contains("poco")
    }

    override fun evaluate(
        deviceProfile: DeviceProfile,
        authorizationState: AuthorizationState,
    ): OemCompatibility {
        val base = genericAdapter.evaluate(deviceProfile, authorizationState)

        val pocoNotes = buildList {
            add(genericAdapter.text(R.string.brands_message_poco_device_detected_1_s_4, deviceProfile.model))
            add(genericAdapter.text(R.string.brands_message_if_an_adb_shell_operation_is_denied_on_poco_5))
            add(genericAdapter.text(R.string.brands_message_an_active_poco_game_turbo_profile_may_override_the_requ_6))
            addAll(base.notes)
        }

        return base.copy(
            adapterId = adapterId,
            displayName = displayName,
            manufacturerMatched = true,
            notes = pocoNotes,
        )
    }
}
