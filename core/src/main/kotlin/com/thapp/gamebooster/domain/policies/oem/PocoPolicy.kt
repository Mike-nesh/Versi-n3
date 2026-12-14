package com.thapp.gamebooster.domain.policies.oem

object PocoPolicy : OemPolicy {
    override val adapterId: String = "poco"

    override fun matches(manufacturer: String, brand: String, model: String): Boolean =
        brand.contains("poco", ignoreCase = true) || model.contains("poco", ignoreCase = true)
}
