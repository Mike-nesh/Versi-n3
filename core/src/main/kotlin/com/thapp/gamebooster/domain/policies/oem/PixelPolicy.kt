package com.thapp.gamebooster.domain.policies.oem

object PixelPolicy : OemPolicy {
    override val adapterId: String = "pixel"

    override fun matches(manufacturer: String, brand: String, model: String): Boolean =
        manufacturer.contains("google", ignoreCase = true) ||
            brand.contains("google", ignoreCase = true) ||
            model.contains("pixel", ignoreCase = true)
}
