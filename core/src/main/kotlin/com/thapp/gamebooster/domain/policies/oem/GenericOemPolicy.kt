package com.thapp.gamebooster.domain.policies.oem

object GenericOemPolicy : OemPolicy {
    override val adapterId: String = "generic"

    override fun matches(manufacturer: String, brand: String, model: String): Boolean = true
}
