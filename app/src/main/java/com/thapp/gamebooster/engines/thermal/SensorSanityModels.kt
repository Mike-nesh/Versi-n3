package com.thapp.gamebooster.engines.thermal

enum class ThermalSensorSource {
    BATTERY_TEMPERATURE_C,
    THERMAL_HEADROOM,
}

enum class SanitySeverity {
    INFO,
    WARNING,
    CRITICAL,
}

enum class SanityFindingType {
    FROZEN_CONFIRMED_BY_REFERENCE,
    CONSTANT_UNCONFIRMED,
    IMPLAUSIBLE_VALUE,
    STATUS_HEADROOM_MISMATCH,
    INSUFFICIENT_DATA,
}

data class SanityFinding(
    val type: SanityFindingType,
    val severity: SanitySeverity,
    val source: ThermalSensorSource?,
    val details: String,
)

data class SensorSanityReport(
    val findings: List<SanityFinding>,
    val sampleCounts: Map<ThermalSensorSource, Int>,
    val evaluatedAtMillis: Long,
) {
    val hasCritical: Boolean
        get() = findings.any { finding -> finding.severity == SanitySeverity.CRITICAL }

    val hasWarnings: Boolean
        get() = findings.any { finding -> finding.severity == SanitySeverity.WARNING }

    val isTrustworthy: Boolean
        get() = !hasCritical && !hasWarnings
}
