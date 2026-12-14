package com.thapp.gamebooster.domain.policies.oem

object SamsungPolicy : OemPolicy {
    override val adapterId: String = "samsung"

    override fun matches(manufacturer: String, brand: String, model: String): Boolean =
        manufacturer.contains("samsung", ignoreCase = true) ||
            brand.contains("samsung", ignoreCase = true)
}
