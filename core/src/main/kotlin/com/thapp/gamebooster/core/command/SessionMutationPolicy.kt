package com.thapp.gamebooster.core.command

object SessionMutationPolicy {
    private val settings = setOf(
        "peak_refresh_rate",
        "min_refresh_rate",
        "haptic_feedback_enabled",
        "sound_effects_enabled",
        "heads_up_notifications_enabled",
        "private_dns_mode",
        "private_dns_specifier",
        "policy_control",
        "window_animation_scale",
        "transition_animation_scale",
        "animator_duration_scale",
        "screen_off_timeout",
        "angle_gl_driver_selection_pkgs",
        "angle_gl_driver_selection_values",
    )

    fun canApply(key: String): Boolean = TuningSpec.validKey(key) &&
        key != "/sys/block/zram0/disksize" && (
        key in settings ||
            key.startsWith("game:") ||
            key.startsWith("overlay:") ||
            key.startsWith("standby:") ||
            key.startsWith("idle:") ||
            key == "wm:density" ||
            key.startsWith("radio:") ||
            key.startsWith("/sys/devices/system/cpu/cpufreq/policy") ||
            key.startsWith("/sys/class/devfreq/") ||
            key.startsWith("/sys/class/kgsl/") ||
            TuningSpec.processScoreKey.matches(key) ||
            key == "/dev/cpuctl/top-app/cpu.uclamp.min" ||
            key == "/sys/class/power_supply/battery/constant_charge_current" ||
            key == "/sys/class/power_supply/battery/battery_charging_enabled" ||
            key == "/sys/block/zram0/comp_algorithm" ||
            key.startsWith("/proc/sys/vm/") ||
            key.startsWith("/proc/sys/net/ipv4/") ||
            key == "/proc/sys/kernel/printk" ||
            key == "/proc/sys/kernel/panic" ||
            key.startsWith("/sys/block/") ||
            ExtendedCatalogSpec.validKey(key)
        )
}
