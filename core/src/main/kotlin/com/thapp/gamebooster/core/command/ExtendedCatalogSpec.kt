package com.thapp.gamebooster.core.command

object ExtendedCatalogSpec {
    const val KEY_WIFI_SCAN_THROTTLE = "wifi_scan_throttle_enabled"
    const val KEY_BLE_SCAN_ALWAYS = "ble_scan_always_enabled"
    const val KEY_AM_CONSTANTS = "activity_manager_constants"
    const val KEY_DEVCFG_MAX_CACHED = "devcfg:activity_manager:max_cached_processes"
    const val KEY_POINTER_SPEED = "pointer_speed"
    const val KEY_INCREASE_TOUCH = "increase_touch_sensibility"
    const val KEY_SPEED_MODE = "speed_mode"
    const val KEY_POWER_MODE = "power_mode"
    const val KEY_HIGH_PERF_OPLUS = "high_performance_mode_on"
    const val KEY_THREE_GESTURE_SCREENSHOT = "three_gesture_screenshot"
    const val KEY_ENABLE_THREE_FINGER = "enable_three_finger_screenshot"
    const val KEY_BACK_INSET_LEFT = "back_gesture_inset_scale_left"
    const val KEY_BACK_INSET_RIGHT = "back_gesture_inset_scale_right"
    const val KEY_REFRESH_RATE_MODE = "refresh_rate_mode"
    const val KEY_NAVIGATION_MODE = "navigation_mode"

    const val NODE_SIMPLE_GPU_ACTIVATE = "/sys/module/simple_gpu_algorithm/parameters/simple_gpu_activate"
    const val NODE_MALI_POWER_POLICY = "/sys/class/misc/mali0/device/power_policy"

    val globalKeys = setOf(KEY_WIFI_SCAN_THROTTLE, KEY_BLE_SCAN_ALWAYS, KEY_AM_CONSTANTS)
    val systemKeys = setOf(
        KEY_POINTER_SPEED,
        KEY_INCREASE_TOUCH,
        KEY_SPEED_MODE,
        KEY_POWER_MODE,
        KEY_HIGH_PERF_OPLUS,
        KEY_THREE_GESTURE_SCREENSHOT,
        KEY_ENABLE_THREE_FINGER,
    )
    val secureKeys = setOf(
        KEY_BACK_INSET_LEFT,
        KEY_BACK_INSET_RIGHT,
        KEY_REFRESH_RATE_MODE,
        KEY_NAVIGATION_MODE,
    )
    val rootNodes = setOf(NODE_SIMPLE_GPU_ACTIVATE, NODE_MALI_POWER_POLICY)

    val allSettingKeys = globalKeys + systemKeys + secureKeys + KEY_DEVCFG_MAX_CACHED

    private val boolPattern = Regex("[01]")
    private val pointerPattern = Regex("-?[0-7]")
    private val floatInsetPattern = Regex("(?:[0-2]\\.[0-9]{1,6}|3\\.0{1,6}|[1-3])")
    private val amConstantsPattern = Regex("[A-Za-z0-9_=.,:/+-]{1,1024}")
    private val maxCachedPattern = Regex("(?:[4-9]|[1-5][0-9]|6[0-4])")
    private val oemWordPattern = Regex("[A-Za-z0-9_]{1,24}")

    fun validKey(key: String): Boolean =
        key in allSettingKeys || key in rootNodes

    fun isRoot(key: String): Boolean = key in rootNodes

    fun settingsNamespace(
        key: String,
        system: Set<String> = systemKeys,
        secure: Set<String> = secureKeys,
    ): String = when (key) {
        in system -> "system"
        in secure -> "secure"
        else -> "global"
    }

    fun validValue(key: String, value: String): Boolean = when (key) {
        KEY_WIFI_SCAN_THROTTLE, KEY_BLE_SCAN_ALWAYS,
        KEY_INCREASE_TOUCH, KEY_HIGH_PERF_OPLUS,
        KEY_THREE_GESTURE_SCREENSHOT, KEY_ENABLE_THREE_FINGER ->
            value == "null" || boolPattern.matches(value)
        KEY_POINTER_SPEED -> value == "null" || pointerPattern.matches(value)
        KEY_BACK_INSET_LEFT, KEY_BACK_INSET_RIGHT ->
            value == "null" || (value.toFloatOrNull()?.let { it in 0.1f..3.0f } == true && floatInsetPattern.matches(value))
        KEY_REFRESH_RATE_MODE -> value == "null" || value in setOf("0", "1", "2")
        KEY_NAVIGATION_MODE -> value == "null" || value in setOf("0", "1", "2")
        KEY_SPEED_MODE, KEY_POWER_MODE -> value == "null" || oemWordPattern.matches(value)
        KEY_AM_CONSTANTS -> value == "null" || (value.length <= 512 && amConstantsPattern.matches(value))
        KEY_DEVCFG_MAX_CACHED -> value == "null" || maxCachedPattern.matches(value)
        NODE_SIMPLE_GPU_ACTIVATE -> value in setOf("0", "1", "Y", "N")
        NODE_MALI_POWER_POLICY -> value.isNotBlank() && value.length <= 64 && Regex("[A-Za-z0-9_]+").matches(value)
        else -> false
    }

    fun normalizeRead(key: String, value: String): String {
        val trimmed = value.trim()
        if (key == NODE_MALI_POWER_POLICY) {
            val active = Regex("\\[([A-Za-z0-9_]+)]").find(trimmed)?.groupValues?.get(1)
            if (active != null) return active
        }
        return trimmed
    }

    fun readCommand(key: String): String = when (key) {
        KEY_DEVCFG_MAX_CACHED -> "device_config get activity_manager max_cached_processes"
        in systemKeys, in secureKeys, in globalKeys -> "settings get ${settingsNamespace(key)} $key"
        in rootNodes -> "cat $key"
        else -> ""
    }

    fun writeCommand(key: String, value: String): String = when {
        key == KEY_DEVCFG_MAX_CACHED && value == "null" ->
            "device_config delete activity_manager max_cached_processes"
        key == KEY_DEVCFG_MAX_CACHED ->
            "device_config put activity_manager max_cached_processes '$value'"
        value == "null" -> "settings delete ${settingsNamespace(key)} $key"
        key in rootNodes -> "printf '%s' '$value' > $key"
        else -> "settings put ${settingsNamespace(key)} $key '$value'"
    }
}
