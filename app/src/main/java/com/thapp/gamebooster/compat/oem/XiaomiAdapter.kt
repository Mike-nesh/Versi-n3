package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.R

import com.thapp.gamebooster.domain.models.compat.AuthorizationState
import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class XiaomiAdapter @Inject constructor(
    private val genericAdapter: GenericOemAdapter,
) : OemAdapter {

    override val adapterId: String = "xiaomi"

    override val displayName: String get() = genericAdapter.text(R.string.brands_message_xiaomi_redmi_miui_hyperos_7)

    override fun matches(deviceProfile: DeviceProfile): Boolean {
        val mfg = deviceProfile.manufacturer.lowercase()
        val brand = deviceProfile.brand.lowercase()
        if (brand.contains("poco")) return false
        return mfg.contains("xiaomi") || brand.contains("xiaomi") || brand.contains("redmi")
    }

    override fun evaluate(
        deviceProfile: DeviceProfile,
        authorizationState: AuthorizationState,
    ): OemCompatibility {
        val base = genericAdapter.evaluate(deviceProfile, authorizationState)

        val xiaomiNotes = buildList {
            add(genericAdapter.text(R.string.brands_message_xiaomi_redmi_device_detected_1_s_8, deviceProfile
                .romName ?: "MIUI / HyperOS"))
            add(genericAdapter.text(R.string.brands_message_if_an_adb_shell_operation_is_denied_on_hyperos_9))
            add(genericAdapter.text(R.string.brands_message_system_thermal_protections_may_limit_the_refresh_rate_d_10))
            addAll(base.notes)
        }

        return base.copy(
            adapterId = adapterId,
            displayName = displayName,
            manufacturerMatched = true,
            notes = xiaomiNotes,
        )
    }
}
