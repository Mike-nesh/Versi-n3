package com.thapp.gamebooster.domain.policies.oem

object XiaomiPolicy : OemPolicy {
    override val adapterId: String = "xiaomi"

    override fun matches(manufacturer: String, brand: String, model: String): Boolean =
        !brand.contains("poco", ignoreCase = true) &&
            (manufacturer.contains("xiaomi", ignoreCase = true) ||
                brand.contains("xiaomi", ignoreCase = true) ||
                brand.contains("redmi", ignoreCase = true))
}
