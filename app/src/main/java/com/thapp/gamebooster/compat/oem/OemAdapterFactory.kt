package com.thapp.gamebooster.compat.oem

import com.thapp.gamebooster.domain.models.compat.DeviceProfile
import com.thapp.gamebooster.domain.policies.oem.OemPolicySelector
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OemAdapterFactory @Inject constructor(
    private val genericAdapter: GenericOemAdapter,
) {
    private val specificAdapters: Map<String, OemAdapter> = listOf(
        PocoAdapter(genericAdapter),
        XiaomiAdapter(genericAdapter),
        SamsungAdapter(genericAdapter),
        MotorolaAdapter(genericAdapter),
        PixelAdapter(genericAdapter),
    ).associateBy(OemAdapter::adapterId)

    fun create(deviceProfile: DeviceProfile): OemAdapter {
        val policy = OemPolicySelector.select(
            manufacturer = deviceProfile.manufacturer,
            brand = deviceProfile.brand,
            model = deviceProfile.model,
        )
        return specificAdapters[policy.adapterId] ?: genericAdapter
    }
}
