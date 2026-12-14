package com.thapp.gamebooster.infrastructure.compat.detector

import com.thapp.gamebooster.engines.display.VariableRefreshAssessment

data class DisplayCapabilities(
    val readable: Boolean,
    val currentResolution: String,
    val currentRefreshRateHz: Float,
    val maxRefreshRateHz: Float,
    val supportedRatesHz: List<Float>,
    val supportsHighRefreshRate: Boolean,
    val ltpoAssessment: VariableRefreshAssessment,
    val hasActiveRefreshLock: Boolean,
    val lockSummary: String,
    val ratesSummary: String? = null,
)
