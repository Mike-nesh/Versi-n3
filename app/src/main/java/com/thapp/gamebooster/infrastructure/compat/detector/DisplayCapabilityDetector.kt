package com.thapp.gamebooster.infrastructure.compat.detector

import com.thapp.gamebooster.R

import com.thapp.gamebooster.engines.display.DisplayEngine
import com.thapp.gamebooster.engines.display.VariableRefreshAssessment
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DisplayCapabilityDetector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val displayEngine: DisplayEngine,
) {

    fun detect(): DisplayCapabilities {
        val pair = displayEngine.readInfoWithLocks()
            ?: return DisplayCapabilities(
                readable = false,
                currentResolution = context.getString(R.string.diagnostics_message_unavailable_44),
                currentRefreshRateHz = 60f,
                maxRefreshRateHz = 60f,
                supportedRatesHz = emptyList(),
                supportsHighRefreshRate = false,
                ltpoAssessment = VariableRefreshAssessment.UNKNOWN,
                hasActiveRefreshLock = false,
                lockSummary = context.getString(R.string
                    .diagnostics_message_displaymanager_did_not_report_any_display_modes_45),
            )

        val (info, lockReport) = pair

        return DisplayCapabilities(
            readable = true,
            currentResolution = info.currentMode.resolutionLabel,
            currentRefreshRateHz = info.currentRefreshRateHz,
            maxRefreshRateHz = info.maxRefreshRateHz,
            supportedRatesHz = info.supportedRefreshRatesHz,
            supportsHighRefreshRate = info.maxRefreshRateHz > 62f,
            ltpoAssessment = info.variableRefreshAssessment,
            hasActiveRefreshLock = lockReport.hasBlockingLock,
            lockSummary = lockReport.summary,
            ratesSummary = if (info.hasMultipleRates) info.describeRates(context) else null,
        )
    }
}
