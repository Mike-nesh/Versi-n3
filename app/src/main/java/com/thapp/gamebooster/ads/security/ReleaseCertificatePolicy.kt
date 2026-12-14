package com.thapp.gamebooster.ads.security

internal object ReleaseCertificatePolicy {
    fun normalize(value: String): String? {
        val normalized = value.trim().replace(":", "").uppercase()
        return normalized.takeIf { it.matches(Regex("[0-9A-F]{64}")) }
    }

    fun matchesReleaseCertificate(actual: String, configured: String): Boolean {
        val fingerprint = normalize(actual) ?: return false
        val expected = normalize(configured) ?: return false
        return fingerprint == expected
    }
}
