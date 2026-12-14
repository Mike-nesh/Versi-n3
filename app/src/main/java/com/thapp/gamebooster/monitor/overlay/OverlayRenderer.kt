package com.thapp.gamebooster.monitor.overlay

import com.thapp.gamebooster.engines.thermal.ThermalStatusLevel
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.thapp.gamebooster.monitor.MonitorSnapshot
import android.content.Context
import com.thapp.gamebooster.R
import kotlin.math.ceil

private const val FPS_WIDTH_SAMPLE = 999.9
private const val FULL_PERCENT_WIDTH_SAMPLE = 100
private const val COLD_TEMPERATURE_WIDTH_SAMPLE = -100.0
private const val NETWORK_LATENCY_WIDTH_SAMPLE = 9_999.9
private const val LINE_HEIGHT_FACTOR = 1.15f
private const val MAX_NETWORK_SAMPLE_AGE_MS = 30_000L
private const val CORNER_RADIUS_DP = 8
private const val LOW_MEMORY_MARK = " ⚠"

class OverlayRenderer(private val context: Context) {
    private val background = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()

    private fun configure(config: OverlayConfig, textSizePx: Float) {
        text.textSize = textSizePx
        text.color = config.textColorArgb
        background.color = config.backgroundColorArgb
    }

    private fun alertLine(level: ThermalStatusLevel) = "⚠ " + context.getString(level.labelRes)

    fun measureBox(config: OverlayConfig, density: Float, textSizePx: Float =
        config.textSizeSp * density, alert: ThermalStatusLevel? = null): Pair<Int, Int> {
        configure(config, textSizePx)
        val rows = listOf(config.showFps, config.showBattery, config.showMemory,
            config.showTemperature).count { it } + (if (config.showNetwork) 2 else 0) +
            (if (config.showFps) 1 else 0) + (if (alert != null) 1 else 0)
        if (rows == 0) return 0 to 0
        val width = buildList {
            if (config.showFps) {
                add(context.getString(R.string.overlay_fps, FPS_WIDTH_SAMPLE.toString()))
                val sample = FPS_WIDTH_SAMPLE.toString()
                add(context.getString(R.string.overlay_frametime, sample, sample, sample))
            }
            if (alert != null) add(alertLine(alert))
            if (config.showBattery) add(context.getString(R.string.overlay_battery,
                FULL_PERCENT_WIDTH_SAMPLE.toString()))
            if (config.showMemory) add(context.getString(R.string.overlay_ram, FULL_PERCENT_WIDTH_SAMPLE.toString()) +
                LOW_MEMORY_MARK)
            if (config.showTemperature) add(context.getString(R.string.overlay_temperature,
                COLD_TEMPERATURE_WIDTH_SAMPLE.toString()))
            if (config.showNetwork) { add(context.getString(R.string.overlay_tcp,
                NETWORK_LATENCY_WIDTH_SAMPLE.toString())); add(
                context.getString(R.string.overlay_jitter, NETWORK_LATENCY_WIDTH_SAMPLE.toString())) }
        }.maxOf(text::measureText)
        return ceil(width + config.paddingDp * density * 2).toInt() to
            ceil(rows * (text.fontMetrics.descent - text.fontMetrics.ascent) * LINE_HEIGHT_FACTOR + config.paddingDp * density * 2).toInt()
    }

    fun render(canvas: Canvas, config: OverlayConfig, snapshot: MonitorSnapshot, density: Float,
        textSizePx: Float = config.textSizeSp * density) {
        configure(config, textSizePx)
        val missing = context.getString(R.string.metric_missing)
        fun number(value: Double?) = value?.takeIf { it.isFinite() }?.let { context.getString(
            R.string.metric_decimal, it) } ?: missing
        val lines = buildList {
            snapshot.thermalAlert?.let { add(alertLine(it)) }
            if (config.showFps) {
                val frames = snapshot.frameRate?.takeIf { it.isReliable }
                add(context.getString(R.string.overlay_fps, number(frames?.framesPerSecond)))
                add(context.getString(R.string.overlay_frametime, number(frames?.averageFrameTimeMillis),
                    number(frames?.minimumFrameTimeMillis?.toDouble()),
                    number(frames?.maximumFrameTimeMillis?.toDouble())))
            }
            if (config.showBattery) add(context.getString(R.string.overlay_battery,
                snapshot.battery?.levelPercent ?: missing))
            if (config.showMemory) add(context.getString(R.string.overlay_ram, snapshot.memory?.usedPercent ?: missing) +
                if (snapshot.memory?.isLowMemory == true) LOW_MEMORY_MARK else "")
            if (config.showTemperature) add(context.getString(R.string.overlay_temperature, number(
                snapshot.battery?.temperatureCelsius?.toDouble())))
            if (config.showNetwork) {
                val sample = snapshot.networkProbe?.takeIf { snapshot.capturedAtMillis - it.sampledAtMillis in 0..MAX_NETWORK_SAMPLE_AGE_MS }
                add(context.getString(R.string.overlay_tcp, number(sample?.averageMillis)))
                add(context.getString(R.string.overlay_jitter, number(sample?.jitterMillis)))
            }
        }
        if (lines.isEmpty()) return
        val padding = config.paddingDp * density
        val lineHeight = (text.fontMetrics.descent - text.fontMetrics.ascent) * LINE_HEIGHT_FACTOR
        bounds.set(0f, 0f, canvas.width.toFloat(), canvas.height.toFloat())
        canvas.drawRoundRect(bounds, CORNER_RADIUS_DP * density, CORNER_RADIUS_DP * density, background)
        var y = padding - text.fontMetrics.ascent
        lines.forEach { line -> canvas.drawText(line, padding, y, text); y += lineHeight }
    }
}
