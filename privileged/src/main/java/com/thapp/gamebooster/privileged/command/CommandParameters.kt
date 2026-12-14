package com.thapp.gamebooster.privileged.command

import com.thapp.gamebooster.core.command.TuningSpec

@JvmInline value class PackageName private constructor(val value: String) {
    companion object { fun of(value: String): PackageName {
        require(com.thapp.gamebooster.core.command.PackageNames.valid(value))
        return PackageName(value)
    } }
}

sealed class SettingKey(val raw: String) {
    val targetPackage: String? get() = raw.substringAfterLast(':').takeIf {
        raw.startsWith("game:") || raw.startsWith("overlay:") ||
            raw.startsWith("standby:") || raw.startsWith("idle:")
    }
    class System private constructor(val setting: Name) : SettingKey(setting.key) {
        enum class Name(val key: String) {
            PEAK_HZ("peak_refresh_rate"), MIN_HZ("min_refresh_rate"), HAPTIC("haptic_feedback_enabled"),
            SOUNDS("sound_effects_enabled"), BANNERS("heads_up_notifications_enabled"),
            DNS_MODE("private_dns_mode"), DNS_HOST("private_dns_specifier")
        }
        companion object { fun of(name: Name) = System(name) }
    }
    class Game(val pkg: PackageName) : SettingKey("game:${pkg.value}")
    class Overlay(val pkg: PackageName) : SettingKey("overlay:${pkg.value}")
    class Standby(val user: Int, val pkg: PackageName) : SettingKey("standby:$user:${pkg.value}") {
        init { require(user in 0..99999) }
    }
    class Radio(val radio: Kind) : SettingKey("radio:${radio.name.lowercase()}") { enum class Kind { NFC, BLUETOOTH } }
    class Node(val path: NodePath) : SettingKey(path.value) { init { require(TuningSpec.validKey(path.value)) } }
    class Legacy internal constructor(raw: String) : SettingKey(raw) { init { require(TuningSpec.validKey(raw)) } }
    companion object {
        fun of(raw: String): SettingKey {
            require(TuningSpec.validKey(raw))
            System.Name.entries.firstOrNull { it.key == raw }?.let { return System.of(it) }
            return when {
                raw.startsWith("game:") -> Game(PackageName.of(raw.substringAfter(':')))
                raw.startsWith("overlay:") -> Overlay(PackageName.of(raw.substringAfter(':')))
                raw.startsWith("standby:") -> raw.split(':').let { Standby(it[1].toInt(), PackageName.of(it[2])) }
                raw.startsWith("radio:") -> Radio(Radio.Kind.valueOf(raw.substringAfter(':').uppercase()))
                raw.startsWith('/') -> Node(NodePath.of(raw))
                else -> Legacy(raw)
            }
        }
    }
}

class SettingValue private constructor(val key: SettingKey, val raw: String) {
    companion object { fun of(key: SettingKey, raw: String): SettingValue {
        require(TuningSpec.validValue(key.raw, raw))
        return SettingValue(key, raw)
    } }
}

@JvmInline value class NodePath private constructor(val value: String) {
    companion object {
        fun of(raw: String): NodePath {
            require(raw.length <= 512 && !raw.contains("..") && Regex("/[A-Za-z0-9_./:+,-]+").matches(raw))
            require(TuningSpec.validKey(raw) ||
                raw in com.thapp.gamebooster.core.command.ExtendedCatalogSpec.rootNodes ||
                Regex("/sys/devices/system/cpu/(cpufreq/policy[0-9]+|cpu[0-9]+/cpufreq)/(scaling_(min_freq|max_freq|governor|available_frequencies|available_governors)|cpuinfo_(min_freq|max_freq))").matches(raw) ||
                Regex("/sys/class/(devfreq/[A-Za-z0-9_.:+,-]+|kgsl/kgsl-3d0(?:/devfreq)?)/(available_frequencies|available_governors|governor|min_freq|max_freq)").matches(raw) ||
                Regex("/sys/class/thermal/thermal_zone[0-9]{1,3}/(type|temp)").matches(raw) ||
                Regex("/proc/[1-9][0-9]{0,8}/(stat|oom_score_adj)").matches(raw) ||
                raw in setOf("/proc/meminfo", "/proc/swaps", "/proc/vmstat", "/dev/cpuctl/top-app/cpu.uclamp.max"))
            return NodePath(raw)
        }
    }
}
