package com.thapp.gamebooster.engines.session
import com.thapp.gamebooster.R

import com.thapp.gamebooster.core.command.TuningSpec

internal suspend fun SessionTuningEngine.gpuControls(number: Int, value: String?): TuningOutcome {
    require(boot() >= 0)
    val base = verifiedGpuBases().firstOrNull() ?: return TuningOutcome(false, false, context.getString(R.string
        .session_message_could_not_verify_the_adreno_node_identity_56))
    val changes = when (number) {
        98, 99, 100 -> listOf("/sys/class/kgsl/kgsl-3d0/" + when (number) { 98 -> "force_rail_on"; 99 ->
            "force_no_nap"; else -> "bus_split" } to "1")
        else -> {
            val raw = readHardware("$base/available_frequencies") ?: error(context.getString(R.string
                .session_message_no_advertised_gpu_frequencies_57))
            val max = transport.read("$base/max_freq")?.toLongOrNull() ?: error(context.getString(R.string
                .session_message_no_readable_gpu_maximum_58))
            val freqs = raw.split(Regex("\\s+")).mapNotNull(String::toLongOrNull).filter { it > 0 && it <= max }
                .distinct().sorted()
            require(freqs.isNotEmpty())
            val frequency = if (number == 144 && value == "equilibrado") freqs.first() else freqs[freqs.size / 2]
            val plan = mutableListOf("$base/min_freq" to frequency.toString())
            if (number == 144) {
                val governors = readHardware("$base/available_governors")?.split(Regex("\\s+")).orEmpty()
                require("msm-adreno-tz" in governors) { context.getString(R.string
                    .session_message_the_adreno_thermal_governor_is_unavailable_59) }
                plan += "$base/governor" to "msm-adreno-tz"
            }
            plan
        }
    }
    return transaction.applyTuningChanges(changes, boot())
}

internal suspend fun SessionTuningEngine.gpuProfile(): TuningOutcome {
    require(boot() >= 0) { context.getString(R.string
        .session_message_cannot_identify_the_boot_for_recovery_of_root_settings_60) }
    val bases = verifiedGpuBases()
    val changes = mutableListOf<Pair<String, String>>()
    for (base in bases) {
        val available = readHardware("$base/available_governors")?.split(Regex("\\s+")).orEmpty()
        val governor = listOf("performance").firstOrNull { it in available } ?: continue
        changes += "$base/governor" to governor
    }
    if (changes.isEmpty()) {
        return TuningOutcome(false, false, context.getString(R.string
            .session_message_no_compatible_gpu_devfreq_node_detected_the_original_co_62))
    }
    return transaction.applyTuningChanges(changes, boot())
}

private suspend fun SessionTuningEngine.verifiedGpuBases(): List<String> {
    val listing = command("ls -d /sys/class/devfreq/*", true)
    val aliases = if (listing.isSuccess) listing.stdout.split(Regex("\\s+")) else emptyList()
    val verified = aliases.distinct().filter { TuningSpec.validKey("$it/governor") && GpuNodeIdentity.isVerifiedAdreno(it) }
    if (verified.isNotEmpty()) return verified
    return listOf("/sys/class/kgsl/kgsl-3d0/devfreq").filter(GpuNodeIdentity::isVerifiedAdreno)
}
