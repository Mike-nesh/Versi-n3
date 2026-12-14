package com.thapp.gamebooster.domain.policies.oem

object MotorolaPolicy : OemPolicy {
    override val adapterId: String = "motorola"

    override fun matches(manufacturer: String, brand: String, model: String): Boolean =
        manufacturer.contains("motorola", ignoreCase = true) ||
            brand.contains("motorola", ignoreCase = true) ||
            brand.equals("moto", ignoreCase = true)
}
