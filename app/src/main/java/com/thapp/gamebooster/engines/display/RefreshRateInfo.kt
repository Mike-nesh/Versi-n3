package com.thapp.gamebooster.engines.display

import android.content.Context
import com.thapp.gamebooster.R
import kotlin.math.roundToInt

fun roundRefreshRate(hz: Float): Float = (hz * 10f).roundToInt() / 10f

data class DisplayModeInfo(
    val modeId: Int,
    val widthPx: Int,
    val heightPx: Int,
    val refreshRateHz: Float,
    val alternativeRefreshRatesHz: List<Float>,
) {
    val resolutionLabel: String
        get() = "${widthPx}x$heightPx"
}

enum class VariableRefreshAssessment {
    NOT_DETECTED,
    POSSIBLE,
    UNKNOWN,
}

data class RefreshRateInfo(
    val displayId: Int,
    val currentMode: DisplayModeInfo,
    val currentRefreshRateHz: Float,
    val supportedModes: List<DisplayModeInfo>,
    val supportedRefreshRatesHz: List<Float>,
    val minRefreshRateHz: Float,
    val maxRefreshRateHz: Float,
    val variableRefreshAssessment: VariableRefreshAssessment,
    val variableRefreshEvidence: String,
    val readAtMillis: Long,
) {
    val hasMultipleRates: Boolean
        get() = supportedRefreshRatesHz.size > 1

    val isRunningBelowMaximum: Boolean
        get() = (currentRefreshRateHz + RATE_TOLERANCE_HZ) < maxRefreshRateHz

    fun ratesForResolution(widthPx: Int, heightPx: Int): List<Float> {
        return supportedModes
            .filter { mode -> mode.widthPx == widthPx && mode.heightPx == heightPx }
            .map { mode -> mode.refreshRateHz }
            .distinct()
            .sorted()
    }

    fun describeRates(context: Context): String {
        if (supportedRefreshRatesHz.isEmpty()) return context.getString(R.string.models_message_unavailable_53)
        return supportedRefreshRatesHz.joinToString(separator = ", ") { rate ->
            if (rate % 1f == 0f) "${rate.toInt()} Hz" else "$rate Hz"
        }
    }

    private companion object {
        const val RATE_TOLERANCE_HZ = 1.0f
    }
}
