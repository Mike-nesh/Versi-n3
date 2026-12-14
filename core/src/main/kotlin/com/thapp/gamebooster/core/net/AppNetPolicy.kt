package com.thapp.gamebooster.core.net

enum class AppNetPolicy { BYPASS, ALLOW, THROTTLE, BLOCK }

enum class ThrottlePreset(val bytesPerSecond: Int?) {
    KB16(16 * 1024),
    KB64(64 * 1024),
    KB128(128 * 1024),
    KB256(256 * 1024),
    CUSTOM(null),
}

data class AppNetRule(
    val packageName: String,
    val policy: AppNetPolicy,
    val preset: ThrottlePreset = ThrottlePreset.KB64,
    val customBytesPerSecond: Int? = null,
) {
    init {
        require(isValidPackage(packageName)) { "Invalid Android package name" }
        require(customBytesPerSecond == null ||
            customBytesPerSecond in MIN_CUSTOM_RATE..MAX_CUSTOM_RATE)
        require(preset != ThrottlePreset.CUSTOM || customBytesPerSecond != null)
    }

    val limitBytesPerSecond: Int?
        get() = if (policy != AppNetPolicy.THROTTLE) null
            else preset.bytesPerSecond ?: customBytesPerSecond

    companion object {
        const val MIN_CUSTOM_RATE = 1024
        const val MAX_CUSTOM_RATE = 16 * 1024 * 1024
        private val PACKAGE = Regex("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+")
        fun isValidPackage(name: String): Boolean =
            name.length in 3..220 && (name == "android" || PACKAGE.matches(name))
    }
}
