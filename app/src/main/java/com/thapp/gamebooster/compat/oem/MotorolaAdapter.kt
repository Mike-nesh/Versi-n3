package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.R

import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MotorolaAdapter @Inject constructor(
    private val genericAdapter: GenericOemAdapter,
) : OemAdapter {

    override val adapterId: String = "motorola"

    override val displayName: String get() = genericAdapter.text(R.string.brands_message_motorola_hello_ui_myux_15)

    override fun matches(deviceProfile: DeviceProfile): Boolean {
        val mfg = deviceProfile.manufacturer.lowercase()
        val brand = deviceProfile.brand.lowercase()
        return mfg.contains("motorola") || brand.contains("motorola") || brand == "moto"
    }

    override fun evaluate(
        deviceProfile: DeviceProfile,
        authorizationState: AuthorizationState,
    ): OemCompatibility {
        val base = genericAdapter.evaluate(deviceProfile, authorizationState)

        val motoNotes = buildList {
            add(genericAdapter.text(R.string.brands_message_motorola_device_detected_1_s_16, deviceProfile.model))
            add(genericAdapter.text(R.string.brands_message_adb_shell_access_depends_on_operation_and_firmware_17))
            add(genericAdapter.text(R.string.brands_message_if_moto_gametime_already_shows_a_monitor_you_can_choose_18))
            addAll(base.notes)
        }

        return base.copy(
            adapterId = adapterId,
            displayName = displayName,
            manufacturerMatched = true,
            notes = motoNotes,
        )
    }
}
