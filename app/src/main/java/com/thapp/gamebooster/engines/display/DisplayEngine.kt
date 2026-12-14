package com.thapp.gamebooster.engines.display

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.system_apis.DisplayModesAdapter
import com.thapp.gamebooster.infrastructure.system_apis.WindowDisplayModeAdapter

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Window
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

@Singleton
class DisplayEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val displayLockDetector: DisplayLockDetector,
    private val displayModesAdapter: DisplayModesAdapter,
    private val windowModeAdapter: WindowDisplayModeAdapter,
) {

    private val mutableRequestedRate = MutableStateFlow<Float?>(null)
    val requestedRefreshRateHz = mutableRequestedRate.asStateFlow()

    fun requestRefreshRate(hz: Float?) {
        mutableRequestedRate.value = hz
    }

    fun readRefreshRateInfo(): RefreshRateInfo? {
        val displayManager = context.getSystemService(DisplayManager::class.java) ?: return null
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return null
        val currentMode = try { display.mode } catch (_: Exception) { null } ?: return null
        val supportedModes = displayModesAdapter.availableModes().map { mode ->
            DisplayModeInfo(
                modeId = mode.modeId,
                widthPx = mode.widthPixels,
                heightPx = mode.heightPixels,
                refreshRateHz = roundRefreshRate(mode.refreshRateHz),
                alternativeRefreshRatesHz = mode.alternativeRefreshRatesHz.map(::roundRefreshRate),
            )
        }.ifEmpty { listOf(currentMode.toModeInfo()) }

        val currentInfo = currentMode.toModeInfo()
        val currentRate = roundRefreshRate(display.refreshRate)
        val rates = supportedModes.map { mode -> mode.refreshRateHz }.distinct().sorted()
        val (assessment, evidence) = assessVariableRefresh(supportedModes, currentInfo)

        return RefreshRateInfo(
            displayId = display.displayId,
            currentMode = currentInfo,
            currentRefreshRateHz = currentRate,
            supportedModes = supportedModes,
            supportedRefreshRatesHz = rates,
            minRefreshRateHz = rates.firstOrNull() ?: currentRate,
            maxRefreshRateHz = rates.lastOrNull() ?: currentRate,
            variableRefreshAssessment = assessment,
            variableRefreshEvidence = evidence,
            readAtMillis = System.currentTimeMillis(),
        )
    }

    fun detectLocks(info: RefreshRateInfo): DisplayLockReport {
        return displayLockDetector.detect(info)
    }

    fun readInfoWithLocks(): Pair<RefreshRateInfo, DisplayLockReport>? {
        val info = readRefreshRateInfo() ?: return null
        return info to detectLocks(info)
    }

    fun findModeIdForRefreshRate(
        info: RefreshRateInfo,
        targetHz: Float,
        toleranceHz: Float = MODE_MATCH_TOLERANCE_HZ,
    ): Int? {
        val width = info.currentMode.widthPx
        val height = info.currentMode.heightPx
        val rate = info.ratesForResolution(width, height)
            .minByOrNull { hz -> abs(hz - targetHz) }
            ?.takeIf { hz -> abs(hz - targetHz) <= toleranceHz }
            ?: return null
        return info.supportedModes
            .firstOrNull { mode -> mode.widthPx == width && mode.heightPx == height && mode.refreshRateHz == rate }
            ?.modeId
    }

    fun applyPreferredModeToWindow(window: Window, modeId: Int?) {
        windowModeAdapter.requestOwnedWindowMode(window, modeId)
    }

    fun isRefreshRateActive(targetHz: Float, toleranceHz: Float = ACTIVE_RATE_TOLERANCE_HZ): Boolean {
        val current = readRefreshRateInfo()?.currentRefreshRateHz ?: return false
        return abs(current - targetHz) <= toleranceHz
    }

    fun observeRefreshRateInfo(): Flow<RefreshRateInfo> = callbackFlow {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        if (displayManager == null) {
            close()
            return@callbackFlow
        }
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    readRefreshRateInfo()?.let { info -> trySend(info) }
                }
            }
        }
        readRefreshRateInfo()?.let { info -> trySend(info) }
        displayManager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        awaitClose { displayManager.unregisterDisplayListener(listener) }
    }.conflate()

    private fun Display.Mode.toModeInfo(): DisplayModeInfo {
        val alternatives = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            alternativeRefreshRates.map { rate -> roundRefreshRate(rate) }.sorted()
        } else {
            emptyList()
        }
        return DisplayModeInfo(
            modeId = modeId,
            widthPx = physicalWidth,
            heightPx = physicalHeight,
            refreshRateHz = roundRefreshRate(refreshRate),
            alternativeRefreshRatesHz = alternatives,
        )
    }

    private fun assessVariableRefresh(
        modes: List<DisplayModeInfo>,
        current: DisplayModeInfo,
    ): Pair<VariableRefreshAssessment, String> {
        val rates = modes
            .filter { mode -> mode.widthPx == current.widthPx && mode.heightPx == current.heightPx }
            .map { mode -> mode.refreshRateHz }
            .distinct()
            .sorted()
        if (rates.size <= 1) {
            return VariableRefreshAssessment.NOT_DETECTED to
                    context.getString(R.string
                        .device_message_only_one_refresh_rate_is_available_at_1_s_variable_refr_24, current
                        .resolutionLabel)
        }
        val minimum = rates.first()
        val maximum = rates.last()
        return if (minimum <= LTPO_LOW_RATE_HZ && maximum >= LTPO_HIGH_RATE_HZ) {
            VariableRefreshAssessment.POSSIBLE to
                    context.getString(R.string
                        .device_message_display_modes_range_from_1_s_hz_to_2_s_hz_at_3_s_these_25, (minimum)
                        .toString(), (maximum).toString(), current.resolutionLabel) +
                    context.getString(R.string
                        .device_message_ltpo_but_the_public_android_api_cannot_confirm_the_pane_26)
        } else {
            VariableRefreshAssessment.UNKNOWN to
                    context.getString(R.string
                        .device_message_several_fixed_rates_1_s_are_available_at_2_s_this_does_27, rates,
                        current.resolutionLabel)
        }
    }

    private companion object {
        const val LTPO_LOW_RATE_HZ = 48f
        const val LTPO_HIGH_RATE_HZ = 90f
        const val MODE_MATCH_TOLERANCE_HZ = 0.5f
        const val ACTIVE_RATE_TOLERANCE_HZ = 0.6f
    }
}
