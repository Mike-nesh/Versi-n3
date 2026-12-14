package com.thapp.gamebooster.monitor.overlay

import android.content.Context

private const val PREVIOUS = "prev_"

@android.annotation.SuppressLint("UseKtx")
class OverlayConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("overlay_config", Context.MODE_PRIVATE)
    fun load(): OverlayConfig = read("")
    fun save(config: OverlayConfig): Boolean = write("", config)
    fun hasPrevious(): Boolean = prefs.contains("${PREVIOUS}corner")
    fun loadPrevious(): OverlayConfig? = if (hasPrevious()) read(PREVIOUS) else null
    fun savePrevious(config: OverlayConfig): Boolean = write(PREVIOUS, config)
    fun clearPrevious(): Boolean = prefs.edit().apply {
        prefs.all.keys.filter { it.startsWith(PREVIOUS) }.forEach { remove(it) }
    }.commit()

    private fun read(p: String): OverlayConfig = OverlayConfig.Default.copy(
        corner = runCatching { OverlayCorner.valueOf(prefs.getString("${p}corner", "TOP_START") ?: "TOP_START") }
            .getOrDefault(OverlayCorner.TOP_START),
        showFps = prefs.getBoolean("${p}fps", false), showBattery = prefs.getBoolean("${p}battery", true),
        showMemory = prefs.getBoolean("${p}memory", false),
        showTemperature = prefs.getBoolean("${p}temperature", false),
        showNetwork = prefs.getBoolean("${p}network", false),
        textSizeSp = prefs.getFloat("${p}textSize", 12f),
        textColorArgb = prefs.getInt("${p}textColor", 0xFFE8EAED.toInt()),
        updateIntervalMillis = prefs.getLong("${p}interval", OverlayConfig.Default.updateIntervalMillis),
        marginDp = prefs.getInt("${p}margin", OverlayConfig.Default.marginDp),
        paddingDp = prefs.getInt("${p}padding", OverlayConfig.Default.paddingDp),
        backgroundColorArgb = prefs.getInt("${p}background", OverlayConfig.Default.backgroundColorArgb),
    ).sanitized()

    private fun write(p: String, config: OverlayConfig): Boolean {
        val safe = config.sanitized()
        return prefs.edit().putString("${p}corner", safe.corner.name).putBoolean("${p}fps", safe.showFps)
            .putBoolean("${p}battery", safe.showBattery).putBoolean("${p}memory", safe.showMemory)
            .putBoolean("${p}temperature", safe.showTemperature).putBoolean("${p}network", safe.showNetwork)
            .putFloat("${p}textSize", safe.textSizeSp).putInt("${p}textColor", safe.textColorArgb)
            .putLong("${p}interval", safe.updateIntervalMillis).putInt("${p}margin", safe.marginDp)
            .putInt("${p}padding", safe.paddingDp).putInt("${p}background", safe.backgroundColorArgb)
            .commit() && read(p) == safe
    }
}
