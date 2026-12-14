package com.thapp.gamebooster.domain.models.compat

data class OemCompatibility(
    val adapterId: String,
    val displayName: String,
    val manufacturerMatched: Boolean,
    val verificationState: OemVerificationState,
    val supportedFeatures: Map<FeatureId, FeatureAvailability>,
    val notes: List<String>,
)
