package com.thapp.gamebooster.domain.policies.oem

interface OemPolicy {
    val adapterId: String
    fun matches(manufacturer: String, brand: String, model: String): Boolean
}
