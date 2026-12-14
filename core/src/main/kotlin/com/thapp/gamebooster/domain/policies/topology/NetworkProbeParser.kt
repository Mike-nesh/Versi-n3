package com.thapp.gamebooster.domain.policies.topology

import com.thapp.gamebooster.domain.models.compat.CommandCapability
import com.thapp.gamebooster.domain.models.compat.ProbeState

object NetworkProbeParser {
    private val denial = Regex("permission denied|securityexception|not allowed|requires.*permission", RegexOption.IGNORE_CASE)
    private val packageLine = Regex("package:([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+|android)")

    fun help(success: Boolean, output: String): CommandCapability {
        if (!success || denial.containsMatchIn(output) || output.isBlank()) return CommandCapability()
        val lines = output.lineSequence().map(String::trim).filter {
            it.matches(Regex("(?:set|add|remove|enable|disable)[-a-z]*[ \\t]+.*(?:firewall|uid-policy|uid-networking).*", RegexOption.IGNORE_CASE))
        }.take(32).map { it.take(256) }.toList()
        val hasHelp = output.contains("help", true) || output.contains("usage", true)
        return CommandCapability(if (hasHelp) ProbeState.OBSERVED else ProbeState.UNVERIFIED, lines)
    }

    fun binary(success: Boolean, output: String, name: String): CommandCapability {
        val version = Regex("(?m)^" + Regex.escape(name) + " v?\\d+\\.\\d+.*$")
        return CommandCapability(
            if (success && version.containsMatchIn(output.trim()) && !denial.containsMatchIn(output))
                ProbeState.OBSERVED else ProbeState.UNVERIFIED,
        )
    }

    fun packages(success: Boolean, output: String): Set<String>? {
        if (!success || output.isBlank()) return null
        val packages = mutableSetOf<String>()
        for (line in output.lineSequence().filter { it.isNotBlank() }) {
            packages += packageLine.matchEntire(line.trim())?.groupValues?.get(1) ?: return null
        }
        return packages.takeIf { "android" in it }
    }

    fun lockdown(success: Boolean, output: String): Boolean? = if (!success) null else when (output.trim()) {
        "1" -> true
        "0" -> false
        else -> null
    }

    fun alwaysOn(success: Boolean, output: String): Pair<Boolean, String?> {
        if (!success) return false to null
        val value = output.trim()
        if (value == "null") return true to null
        val valid = packageLine.matchEntire("package:$value") != null
        return valid to value.takeIf { valid }
    }
}
