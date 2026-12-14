package com.thapp.gamebooster.privileged.command

import com.thapp.gamebooster.core.command.SessionDeviceSpec
import com.thapp.gamebooster.core.command.TuningSpec

object CommandValidator {

    private val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val DENSITY_REGEX = Regex("^\\d{2,4}$")
    private val UID_REGEX = Regex("^\\d{1,7}$")
    private val HEX_CPU_MASK_REGEX = Regex("^[0-9a-fA-F]{1,8}$")

    private fun validateDensity(value: String): Boolean =
        DENSITY_REGEX.matches(value) &&
            value.toIntOrNull() in SessionDeviceSpec.DENSITY_MIN_APPLY..SessionDeviceSpec.DENSITY_MAX

    fun validateUid(value: String): Boolean =
        UID_REGEX.matches(value)

    fun validatePackage(value: String): Boolean =
        value.length in 3..255 && PACKAGE_REGEX.matches(value)

    fun validatePackageNotOwn(packageName: String, ownPackage: String): Boolean =
        validatePackage(packageName) && packageName != ownPackage

    private fun validateRefreshRateHz(hz: Float): Boolean =
        !hz.isNaN() && hz in TuningSpec.refreshApplyHz

    private fun validateScreenTimeoutMillis(timeoutMillis: Int): Boolean =
        timeoutMillis in TuningSpec.screenTimeoutApplyMillis

    private fun validateTcpCongestion(algo: String): Boolean =
        algo in TuningSpec.tcpApplyAlgorithms

    fun validateApplyValue(key: String, value: String): Boolean = when (key) {
        "wm:density" -> value == "reset" || validateDensity(value)
        in TuningSpec.refreshKeys -> value == "null" || value.toFloatOrNull()?.let(::validateRefreshRateHz) == true
        "screen_off_timeout" -> value == "null" || value.toIntOrNull()?.let(::validateScreenTimeoutMillis) == true
        "/proc/sys/net/ipv4/tcp_congestion_control" -> validateTcpCongestion(value)
        else -> true
    }

    fun validateHexMask(mask: String): Boolean =
        HEX_CPU_MASK_REGEX.matches(mask.trim())

    fun validateRenicePriority(priority: Int): Boolean =
        priority in -20..19

    fun rejectInjection(raw: String): Boolean {
        if (raw.any { ch -> ch == '\n' || ch == '\r' || ch == '\u0000' }) return true
        val forbidden = listOf(";", "&&", "||", "`", "$(", ">", "<", "|", "&")
        return forbidden.any { token -> raw.contains(token) }
    }
}
