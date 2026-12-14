package com.thapp.gamebooster.engines.session
import com.thapp.gamebooster.R

import com.thapp.gamebooster.core.command.TuningSpec

internal suspend fun SessionTuningEngine.cpuPresetChanges(choice: String): List<Pair<String, String>> {
    require(choice in setOf("competitivo", "equilibrado", "ahorro"))
    require(boot() >= 0)
    val paths = cpuPolicies()
    require(paths.isNotEmpty()) { context.getString(R.string.session_message_no_readable_cpu_policies_41) }
    val plan = mutableListOf<Pair<String, String>>()
    for (base in paths) {
        val governors = readHardware("$base/scaling_available_governors")?.split(Regex("\\s+")).orEmpty()
        val governor = if (choice == "competitivo") "performance" else "schedutil"
        require(governor in governors) { context.getString(R.string
            .session_message_the_cluster_does_not_advertise_1_s_42, governor) }
        val maximum = transport.read("$base/scaling_max_freq")?.toLongOrNull() ?: error(context.getString(R
            .string.session_message_cpu_maximum_is_unreadable_43))
        val frequencies = readHardware("$base/scaling_available_frequencies")?.split(Regex("\\s+"))
            ?.mapNotNull(String::toLongOrNull)?.filter { it > 0 && it <= maximum }?.distinct()?.sorted().orEmpty()
        require(frequencies.isNotEmpty()) { context.getString(R.string
            .session_message_no_verifiable_cpu_frequency_steps_44) }
        val fraction = when (choice) { "competitivo" -> 1.0; "equilibrado" -> 0.85; else -> 0.60 }
        val targetMax = frequencies.lastOrNull { it <= maximum * fraction } ?: frequencies.first()
        val targetMin = if (choice == "competitivo") frequencies.firstOrNull { it >= targetMax * 0.60 } ?:
            frequencies.first() else frequencies.first()
        plan += "$base/scaling_min_freq" to targetMin.toString()
        plan += "$base/scaling_max_freq" to targetMax.toString()
        plan += "$base/scaling_governor" to governor
    }
    return plan
}

internal suspend fun SessionTuningEngine.cpuGovernor(targetGovernor: String): TuningOutcome {
    require(boot() >= 0) { context.getString(R.string
        .session_message_cannot_identify_the_boot_for_recovery_of_root_settings_45) }
    val paths = cpuPolicies()
    if (paths.isEmpty()) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_no_compatible_cpu_policies_found_47))
    }
    val changes = mutableListOf<Pair<String, String>>()
    for (base in paths) {
        val available = readHardware("$base/scaling_available_governors")?.split(Regex("\\s+")).orEmpty()
        if (targetGovernor in available) {
            changes += "$base/scaling_governor" to targetGovernor
        }
    }
    if (changes.isEmpty()) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_the_kernel_does_not_advertise_governor_1_s_in_the_cpu_c_48, targetGovernor))
    }
    return transaction.applyTuningChanges(changes, boot()).let {
        if (!it.verified) return@let it
        it.copy(detail = context.getString(R.string
            .session_message_1_s_governor_2_s_applied_to_3_s_4_s_compatible_clusters_49, it.detail,
            targetGovernor, (changes.size).toString(), (paths.size).toString()))
    }
}

internal suspend fun SessionTuningEngine.cpuFrequencyCap(): TuningOutcome {
    require(boot() >= 0) { context.getString(R.string
        .session_message_cannot_identify_the_boot_for_recovery_of_root_settings_50) }
    val paths = cpuPolicies()
    if (paths.isEmpty()) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_no_compatible_cpu_policies_found_52))
    }
    val changes = mutableListOf<Pair<String, String>>()
    for (base in paths) {
        val max = readHardware("$base/scaling_max_freq")?.toLongOrNull() ?: continue
        val min = readHardware("$base/scaling_min_freq")?.toLongOrNull() ?: continue
        val freqs = readHardware("$base/scaling_available_frequencies") ?: continue
        val target = TuningSpec.cappedFrequency(freqs, min, max) ?: continue
        changes += "$base/scaling_max_freq" to "$target"
    }
    if (changes.isEmpty()) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_the_kernel_does_not_expose_compatible_frequency_steps_f_53))
    }
    return transaction.applyTuningChanges(changes, boot()).let {
        if (!it.verified) return@let it
        it.copy(detail = context.getString(R.string
            .session_message_1_s_an_85_limit_was_applied_to_2_s_3_s_clusters_to_atte_54, it.detail, (changes
            .size).toString(), (paths.size).toString()))
    }
}

private suspend fun SessionTuningEngine.cpuPolicies(): List<String> {
    val listing = command("ls -d /sys/devices/system/cpu/cpufreq/policy*", true)
    val policies = listing.stdout.split(Regex("\\s+")).filter { TuningSpec.validKey("$it/scaling_governor") }.distinct()
    if (listing.isSuccess && policies.isNotEmpty()) return policies
    val fallback = "/sys/devices/system/cpu/cpu0/cpufreq"
    return if (readHardware("$fallback/scaling_governor") != null) listOf(fallback) else emptyList()
}
