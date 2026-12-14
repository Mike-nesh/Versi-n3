package com.thapp.gamebooster.engines.dns

import com.thapp.gamebooster.core.command.TuningSpec

internal object PrivateDnsTarget {
    fun isValidHostname(value: String): Boolean = TuningSpec.validHostname(value)

    fun normalizeObservedSpecifier(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

    fun specifier(mode: PrivateDnsMode, requested: String?): String? =
        if (mode == PrivateDnsMode.HOSTNAME) requested?.trim() else null

    fun matchesPrivateDnsTarget(state: PrivateDnsState, mode: PrivateDnsMode, specifier: String?): Boolean {
        if (!state.readable || mode == PrivateDnsMode.UNKNOWN || state.mode != mode) {
            return false
        }
        val observed = normalizeObservedSpecifier(state.rawSpecifierValue)
        return if (mode == PrivateDnsMode.HOSTNAME) {
            specifier != null && isValidHostname(specifier) && observed == specifier
        } else {
            specifier == null && observed == null
        }
    }
}
