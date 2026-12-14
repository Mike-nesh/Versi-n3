package com.thapp.gamebooster.core.command

import java.util.Locale

class RecordedProcessEnded : Exception("The recorded process has ended")

object TuningSpec {
    const val PROCESS_ENDED = "RECORDED_PROCESS_ENDED"
    private val pkg = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val cpu = Regex("/sys/devices/system/cpu/(?:cpufreq/policy[0-9]+|cpu0/cpufreq)/(scaling_governor|scaling_max_freq|scaling_min_freq)")
    private val gpu = Regex("/sys/class/(?:devfreq/[A-Za-z0-9_.:,-]*(?:gpu|mali|kgsl)[A-Za-z0-9_.:,-]*|kgsl/kgsl-3d0/devfreq)/(governor|max_freq|min_freq)")

    val processScoreKey = Regex("/proc/([1-9][0-9]{0,8})/oom_score_adj:([0-9]{1,20})")
    private val zram = Regex("/sys/block/zram0/(comp_algorithm|disksize)")
    private val vm = Regex("/proc/sys/vm/(swappiness|page-cluster|vfs_cache_pressure|dirty_ratio|dirty_background_ratio)")
    private val net = Regex("/proc/sys/net/ipv4/(tcp_congestion_control|tcp_low_latency|tcp_fastopen|tcp_timestamps|tcp_sack|tcp_dsack|tcp_notsent_lowat)")
    private val token = Regex("[A-Za-z0-9_.:+,=-]{1,2048}")

    val restoreOnlyKeys = emptySet<String>()

    val refreshApplyHz = 24f..240f
    val screenTimeoutApplyMillis = 15_000..1_800_000
    val tcpApplyAlgorithms = setOf("bbr", "westwood", "cubic", "reno")
    val zramAlgorithms = setOf("lz4", "zstd", "lzo", "lzo-rle", "deflate")
    val angleDriverValues = setOf("angle", "native", "default")
    val privateDnsModes = setOf("off", "opportunistic", "hostname")
    private val hostname = Regex(
        "^([a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)(\\.[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)+$",
    )

    fun validHostname(value: String): Boolean = value.length in 4..253 && hostname.matches(value)

    val refreshKeys = setOf("peak_refresh_rate", "min_refresh_rate")
    val systemKeys = refreshKeys + setOf(
        "screen_brightness_mode",
        "screen_off_timeout",
        "haptic_feedback_enabled",
        "sound_effects_enabled",
    ) + ExtendedCatalogSpec.systemKeys
    val secureKeys = setOf(
        "multi_press_timeout",
        "long_press_timeout",
    ) + ExtendedCatalogSpec.secureKeys
    val globalKeys = setOf(
        "angle_gl_driver_selection_pkgs",
        "angle_gl_driver_selection_values",
        "private_dns_mode",
        "heads_up_notifications_enabled",
        "private_dns_specifier",
        "policy_control",
        "window_animation_scale",
        "transition_animation_scale",
        "animator_duration_scale",
    ) + ExtendedCatalogSpec.globalKeys

    fun isRoot(key: String): Boolean = key.startsWith("/sys/") || key.startsWith("/proc/") || key == "/dev/cpuctl/top-app/cpu.uclamp.min"

    fun validKey(key: String): Boolean {
        if (key.contains("..")) return false
        if (ExtendedCatalogSpec.validKey(key)) return true
        if (SessionDeviceSpec.handles(key)) return true
        return key in restoreOnlyKeys || key in systemKeys ||
                key in secureKeys ||
                key in globalKeys ||
                key.startsWith("game:") && pkg.matches(key.removePrefix("game:")) ||
                key.startsWith("overlay:") && pkg.matches(key.removePrefix("overlay:")) ||
                processScoreKey.matches(key) || cpu.matches(key) ||
                gpu.matches(key) ||
                zram.matches(key) ||
                vm.matches(key) ||
                net.matches(key)
    }

    fun validValue(key: String, value: String): Boolean {
        if (ExtendedCatalogSpec.validKey(key)) return ExtendedCatalogSpec.validValue(key, value)
        if (SessionDeviceSpec.handles(key)) return SessionDeviceSpec.validValue(key, value)
        if (!validKey(key)) return false
        if (processScoreKey.matches(key)) return value.toIntOrNull() in -1000..1000
        if (value == "null") return !isRoot(key) && !key.startsWith("game:")
        if (key in refreshKeys) return value.toFloatOrNull()?.let { it.isFinite() && it in 0f..360f } == true
        if (key.startsWith("game:")) return value in setOf("1", "2", "3", "4")
        if (key.startsWith("overlay:")) return token.matches(value)
        if (key == "angle_gl_driver_selection_pkgs") return value.isEmpty() || value.split(',').all { pkg.matches(it) }
        if (key == "angle_gl_driver_selection_values") return value.isEmpty() || value.split(',').all { it in angleDriverValues }
        if (key == "private_dns_mode") return value in privateDnsModes
        if (key == "private_dns_specifier") return value.isEmpty() || validHostname(value)
        if (key == "policy_control") return value == "null" || Regex("[A-Za-z0-9_.*=,-]{1,200}").matches(value)
        if (key in setOf("screen_brightness_mode", "haptic_feedback_enabled", "sound_effects_enabled", "heads_up_notifications_enabled")) return value in setOf("0", "1")
        if (key in setOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")) {
            return value.toFloatOrNull()?.let { it.isFinite() && it in 0f..5f } == true
        }
        if (key == "screen_off_timeout" || key in secureKeys) {
            return value.toLongOrNull()?.let { it in 100L..86_400_000L } == true
        }
        if (key == "/proc/sys/net/ipv4/tcp_congestion_control") {
            return value in tcpApplyAlgorithms || value in setOf("bic", "htcp")
        }
        if (key == "/proc/sys/vm/swappiness") return value.toIntOrNull() in 0..100
        if (key == "/proc/sys/vm/page-cluster") return value.toIntOrNull() in 0..3
        if (key == "/proc/sys/vm/vfs_cache_pressure") return value.toIntOrNull() in 50..200
        if (key == "/proc/sys/vm/dirty_ratio") return value.toIntOrNull() in 5..60
        if (key == "/proc/sys/vm/dirty_background_ratio") return value.toIntOrNull() in 2..40
        if (key == "/proc/sys/net/ipv4/tcp_fastopen") return value.toIntOrNull() in 0..3
        if (key == "/proc/sys/net/ipv4/tcp_notsent_lowat") return value.toIntOrNull() in 0..1_048_576
        if (key in setOf(
                "/proc/sys/net/ipv4/tcp_low_latency",
                "/proc/sys/net/ipv4/tcp_timestamps",
                "/proc/sys/net/ipv4/tcp_sack",
                "/proc/sys/net/ipv4/tcp_dsack",
            )
        ) {
            return value in setOf("0", "1")
        }
        if (key == "/sys/block/zram0/comp_algorithm") {
            return value in zramAlgorithms
        }
        if (key.endsWith("governor")) return Regex("[a-zA-Z0-9_-]{1,64}").matches(value)
        if (key.endsWith("scaling_max_freq") || key.endsWith("max_freq") || key.endsWith("min_freq") || key.endsWith("disksize")) {
            return value.toLongOrNull()?.let { it > 0L && it <= 17_179_869_184L } == true
        }
        return value.toLongOrNull()?.let { it in 0L..10_000_000_000L } == true
    }

    fun settingsNamespace(key: String): String =
        ExtendedCatalogSpec.settingsNamespace(key, systemKeys, secureKeys)

    fun buildReadCommand(key: String): String {
        require(validKey(key))
        if (ExtendedCatalogSpec.validKey(key)) return ExtendedCatalogSpec.readCommand(key)
        if (SessionDeviceSpec.handles(key)) return SessionDeviceSpec.buildReadCommand(key)
        return when {
            key.startsWith("game:") -> "cmd game list-modes ${key.removePrefix("game:")}"
            key.startsWith("overlay:") -> "device_config get game_overlay ${key.removePrefix("overlay:")}"
            isRoot(key) -> "cat $key"
            else -> "settings get ${settingsNamespace(key)} $key"
        }
    }

    fun buildWriteCommand(key: String, value: String): String {
        require(validValue(key, value))
        if (ExtendedCatalogSpec.validKey(key)) return ExtendedCatalogSpec.writeCommand(key, value)
        if (SessionDeviceSpec.handles(key)) return SessionDeviceSpec.buildWriteCommand(key, value)
        return when {
            key.startsWith("game:") -> "cmd game mode $value ${key.removePrefix("game:")}"
            key.startsWith("overlay:") -> if (value == "null") {
                "device_config delete game_overlay ${key.removePrefix("overlay:")}"
            } else {
                "device_config put game_overlay ${key.removePrefix("overlay:")} '$value'"
            }
            isRoot(key) -> "printf '%s' '$value' > $key"
            else -> {
                val namespace = settingsNamespace(key)
                if (value == "null") "settings delete $namespace $key" else "settings put $namespace $key '$value'"
            }
        }
    }

    fun extractNodeValue(key: String, stdout: String): String? {
        if (ExtendedCatalogSpec.validKey(key)) {
            val normalized = ExtendedCatalogSpec.normalizeRead(key, stdout)
            return normalized.takeIf { ExtendedCatalogSpec.validValue(key, it) }
        }
        if (SessionDeviceSpec.handles(key)) return SessionDeviceSpec.extractNodeValue(key, stdout)
        val raw = when {
            key.startsWith("game:") -> {
                Regex("current mode:\\s*([A-Za-z]+|[1-4])(?=,|\\s|$)", RegexOption.IGNORE_CASE)
                    .find(stdout)?.groupValues?.get(1)?.let(::gameModeNumber)?.toString() ?: return null
            }
            key == "/sys/block/zram0/comp_algorithm" -> {
                Regex("\\[([A-Za-z0-9_-]+)]").find(stdout)?.groupValues?.get(1) ?: stdout.trim()
            }
            else -> stdout.trim()
        }
        return raw.takeIf { validValue(key, it) }
    }

    fun gameModeNumber(value: String): Int? = when (value.trim().lowercase(Locale.ROOT)) {
        "standard", "1" -> 1
        "performance", "2" -> 2
        "battery", "3" -> 3
        "custom", "4" -> 4
        else -> null
    }

    fun availableGameModes(stdout: String): Set<Int> =
        Regex("available game modes:\\s*\\[([^]]*)]", RegexOption.IGNORE_CASE)
            .find(stdout)?.groupValues?.get(1)?.split(',')?.mapNotNull(::gameModeNumber)?.toSet().orEmpty()

    fun same(key: String, first: String, second: String): Boolean = when {
        ExtendedCatalogSpec.validKey(key) -> {
            val a = ExtendedCatalogSpec.normalizeRead(key, first)
            val b = ExtendedCatalogSpec.normalizeRead(key, second)
            if (key in setOf(ExtendedCatalogSpec.KEY_BACK_INSET_LEFT, ExtendedCatalogSpec.KEY_BACK_INSET_RIGHT)) {
                a == b || a.toFloatOrNull()?.let { it == b.toFloatOrNull() } == true
            } else {
                a == b
            }
        }
        key in refreshKeys || key in setOf(
            "window_animation_scale",
            "transition_animation_scale",
            "animator_duration_scale",
            "/dev/cpuctl/top-app/cpu.uclamp.min",
        ) -> first == second || first.toFloatOrNull()?.let { it == second.toFloatOrNull() } == true
        else -> first == second
    }

    fun mergeOverlay(previous: String, mode: Int, scale: String?, fps: Int?, clearFps: Boolean = false): String {
        require(mode in 2..3)
        require(scale == null || scale in setOf("0.75", "0.85", "1.0"))
        require(fps == null || fps in setOf(30, 40, 45, 60, 90, 120))
        val sections = if (previous == "null" || previous.isBlank()) mutableListOf() else previous.split(':').toMutableList()
        val index = sections.indexOfFirst { it.split(',').contains("mode=$mode") }
        val fields = if (index < 0) {
            linkedMapOf("mode" to "$mode")
        } else {
            sections[index].split(',').associate {
                val parts = it.split('=', limit = 2)
                require(parts.size == 2)
                parts[0] to parts[1]
            }.toMutableMap()
        }
        scale?.let { fields["downscaleFactor"] = it }
        if (clearFps && fps == null) fields["fps"] = "0"
        fps?.let { fields["fps"] = "$it" }
        val replacement = fields.entries.joinToString(",") { "${it.key}=${it.value}" }
        if (index < 0) sections.add(replacement) else sections[index] = replacement
        return sections.joinToString(":").also { require(token.matches(it)) }
    }

    fun cappedFrequency(available: String, minimum: Long, maximum: Long): Long? = available
        .split(Regex("\\s+")).mapNotNull(String::toLongOrNull)
        .filter { it >= minimum && it < maximum && it <= maximum * 0.85 }
        .maxOrNull()

    fun allowsWrite(command: String, root: Boolean) = LegacyTuningGrammar.allowsWrite(command, root)
    fun allowsRead(command: String, root: Boolean) = LegacyTuningGrammar.allowsRead(command, root)
}
