package com.thapp.gamebooster.domain.policies.oem

object OemPolicySelector {
    private val policies: List<OemPolicy> = listOf(
        PocoPolicy,
        XiaomiPolicy,
        SamsungPolicy,
        MotorolaPolicy,
        PixelPolicy,
    )

    fun select(manufacturer: String, brand: String, model: String): OemPolicy =
        policies.firstOrNull { it.matches(manufacturer, brand, model) } ?: GenericOemPolicy
}
