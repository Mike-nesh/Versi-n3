package com.thapp.gamebooster.core.command

object SessionDeviceSpec {
    const val DENSITY_MIN_APPLY = 120
    const val DENSITY_MIN_RESTORE = 72
    const val DENSITY_MAX = 1000
    const val BLUETOOTH_STATE_COMMAND = "dumpsys bluetooth_manager | grep -im 1 -E '^[[:space:]]*state:'"
    private val packagePattern = "[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+"
    private val standby = Regex("standby:([0-9]{1,5}):($packagePattern)")
    private val idle = Regex("idle:($packagePattern)")
    private val queue = Regex("/sys/block/(mmcblk[0-9]{1,2}|sd[a-z]|nvme[0-9]n[0-9])/queue/(scheduler|read_ahead_kb|nr_requests|iostats)")
    private val thermal = Regex("cat /sys/class/thermal/thermal_zone[0-9]{1,3}/(type|temp)")
    val fixedKeys = setOf("wm:density", "radio:nfc", "radio:bluetooth", "/proc/sys/kernel/printk", "/proc/sys/kernel/panic",
        "/sys/class/kgsl/kgsl-3d0/force_rail_on", "/sys/class/kgsl/kgsl-3d0/force_no_nap", "/sys/class/kgsl/kgsl-3d0/bus_split",
        "/dev/cpuctl/top-app/cpu.uclamp.min", "/sys/class/power_supply/battery/constant_charge_current",
        "/sys/class/power_supply/battery/battery_charging_enabled")
    fun handles(key: String) = key in fixedKeys || standby.matches(key) || idle.matches(key) || queue.matches(key)

    fun validValue(key: String, value: String): Boolean = when {
        !handles(key) -> false
        key == "/dev/cpuctl/top-app/cpu.uclamp.min" -> value.toDoubleOrNull()?.let { it.isFinite() && it in 0.0..100.0 } == true
        key == "/sys/class/power_supply/battery/constant_charge_current" -> value.toLongOrNull()?.let { it in 1..20_000_000 } == true
        key == "wm:density" -> value == "reset" || value.toIntOrNull() in DENSITY_MIN_RESTORE..DENSITY_MAX
        key == "/sys/class/power_supply/battery/battery_charging_enabled" || key.startsWith("radio:") || key.startsWith("/sys/class/kgsl/") || idle.matches(key) -> value in setOf("0", "1")
        standby.matches(key) -> value.toIntOrNull() in setOf(5, 10, 20, 30, 40, 45, 50)
        key.endsWith("/scheduler") -> Regex("[a-z][a-z0-9_-]{0,31}").matches(value)
        key == "/proc/sys/kernel/printk" -> value.split(' ').let { it.size == 4 && it.all { part -> part.toIntOrNull() in 0..15 } }
        key == "/proc/sys/kernel/panic" -> value.toIntOrNull()?.let { it >= -1 } == true
        key.endsWith("/iostats") -> value in setOf("0", "1")
        else -> value.toIntOrNull()?.let { it in 0..1_048_576 } == true
    }

    fun buildReadCommand(key: String): String {
        require(handles(key))
        return when {
            key == "wm:density" -> "wm density"
            key == "radio:nfc" -> "cmd nfc status"
            key == "radio:bluetooth" -> BLUETOOTH_STATE_COMMAND
            standby.matches(key) -> standby.matchEntire(key)!!.groupValues.let { "am get-standby-bucket --user ${it[1]} ${it[2]}" }
            idle.matches(key) -> "cmd deviceidle whitelist"
            else -> "cat $key"
        }
    }

    fun buildWriteCommand(key: String, value: String): String {
        require(validValue(key, value))
        return when {
            key == "wm:density" -> "wm density $value"
            key == "radio:nfc" -> if (value == "1") "cmd nfc enable-nfc" else "cmd nfc disable-nfc"
            key == "radio:bluetooth" -> if (value == "1") "cmd bluetooth_manager enable" else "cmd bluetooth_manager disable"
            standby.matches(key) -> standby.matchEntire(key)!!.groupValues.let { "am set-standby-bucket --user ${it[1]} ${it[2]} $value" }
            idle.matches(key) -> "cmd deviceidle whitelist ${if (value == "1") "+" else "-"}${key.removePrefix("idle:")}"
            else -> "printf '%s' '$value' > $key"
        }
    }

    fun extractNodeValue(key: String, output: String): String? {
        val raw = when {
            key == "wm:density" -> {
                if (physicalDensity(output) == null) return null
                Regex("(?m)^Override density: ([0-9]+)\\s*$").find(output)?.groupValues?.get(1) ?: "reset"
            }
            key == "radio:nfc" -> when (output.trim()) { "Nfc is enabled" -> "1"; "Nfc is disabled" -> "0"; else -> return null }
            key == "radio:bluetooth" -> when (Regex("(?im)^[ \\t]*state:[ \\t]*(ON|OFF)[ \\t]*$").find(output)?.groupValues?.get(1)?.uppercase()) {
                "ON" -> "1"; "OFF" -> "0"; else -> return null
            }
            idle.matches(key) -> {
                val pkg = key.removePrefix("idle:")
                val lines = output.lineSequence().filter { it.isNotBlank() }.toList()

                if (lines.isEmpty() || lines.any { !Regex("(system|system-excidle|user),$packagePattern,[0-9]+").matches(it.trim()) }) return null
                if (lines.any { it.startsWith("system") && it.split(',').getOrNull(1) == pkg }) return null
                if (lines.any { it.startsWith("user,$pkg,") }) "1" else "0"
            }
            key.endsWith("/scheduler") -> Regex("\\[([a-z][a-z0-9_-]*)]").find(output)?.groupValues?.get(1) ?: return null
            key == "/proc/sys/kernel/printk" -> output.trim().split(Regex("\\s+")).joinToString(" ")
            else -> output.trim()
        }
        return raw.takeIf { validValue(key, it) }
    }

    fun physicalDensity(output: String): Int? = Regex("(?m)^Physical density: ([0-9]+)\\s*$")
        .find(output)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in DENSITY_MIN_RESTORE..DENSITY_MAX }

    fun allowsRead(command: String, root: Boolean): Boolean {
        if (root) return command == "cat /dev/cpuctl/top-app/cpu.uclamp.max" || command.startsWith("cat ") && handles(command.removePrefix("cat ")) && command.removePrefix("cat ").startsWith('/')
        return command in setOf("wm density", "cmd nfc status", BLUETOOTH_STATE_COMMAND, "cmd deviceidle whitelist", "am get-current-user", "ls -1 /sys/class/thermal/") ||
            Regex("pidof $packagePattern").matches(command) || Regex("cat /proc/[1-9][0-9]{0,8}/(stat|oom_score_adj)").matches(command) ||
            Regex("am get-standby-bucket --user [0-9]{1,5} $packagePattern").matches(command) || thermal.matches(command)
    }

    fun allowsWrite(command: String, root: Boolean): Boolean {
        val candidates = mutableListOf<Pair<String, String>>()
        Regex("wm density (reset|[0-9]+)").matchEntire(command)?.let { candidates += "wm:density" to it.groupValues[1] }
        if (command == "cmd nfc enable-nfc") candidates += "radio:nfc" to "1"
        if (command == "cmd nfc disable-nfc") candidates += "radio:nfc" to "0"
        if (command == "cmd bluetooth_manager enable") candidates += "radio:bluetooth" to "1"
        if (command == "cmd bluetooth_manager disable") candidates += "radio:bluetooth" to "0"
        Regex("am set-standby-bucket --user ([0-9]{1,5}) ($packagePattern) ([0-9]+)").matchEntire(command)?.let {
            candidates += "standby:${it.groupValues[1]}:${it.groupValues[2]}" to it.groupValues[3]
        }
        Regex("cmd deviceidle whitelist ([+-])($packagePattern)").matchEntire(command)?.let {
            candidates += "idle:${it.groupValues[2]}" to if (it.groupValues[1] == "+") "1" else "0"
        }
        Regex("printf '%s' '([^']*)' > (/[^ ]+)").matchEntire(command)?.let { candidates += it.groupValues[2] to it.groupValues[1] }
        return candidates.any { (key, value) ->
            key.startsWith('/') == root && validValue(key, value) && buildWriteCommand(key, value) == command
        }
    }
}
