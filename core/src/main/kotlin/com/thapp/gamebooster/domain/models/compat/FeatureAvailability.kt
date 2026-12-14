package com.thapp.gamebooster.domain.models.compat

data class FeatureAvailability(
    val featureId: FeatureId,
    val support: FeatureSupport,
    val reason: String,
    val verificationMethod: String,
    val canBeRechecked: Boolean,
)
