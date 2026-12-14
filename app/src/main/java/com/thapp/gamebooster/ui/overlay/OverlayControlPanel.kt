@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.overlay

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.monitor.overlay.OverlayConfig
import com.thapp.gamebooster.monitor.overlay.OverlayConfigStore
import com.thapp.gamebooster.monitor.overlay.OverlayCorner
import com.thapp.gamebooster.monitor.overlay.OverlayPermissionHelper
import com.thapp.gamebooster.monitor.overlay.OverlayService
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbSwitch
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.components.OnResumeEffect
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val COLOR_ICE = 0xFFE8EAED.toInt()
private const val COLOR_GREEN = 0xFF00E676.toInt()
private const val COLOR_CYAN = 0xFF00E5FF.toInt()
private const val COLOR_AMBER = 0xFFFFB300.toInt()

internal enum class OverlayMetricField { FPS, BATTERY, MEMORY, TEMPERATURE, NETWORK }

internal data class OverlayUiState(
    val hasPermission: Boolean = false,
    val running: Boolean = false,
    val starting: Boolean = false,
    val config: OverlayConfig = OverlayConfig.Default,
    val error: String? = null,
)

@HiltViewModel
class OverlayControlViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {
    private val store = OverlayConfigStore(context)
    private val mutableState = MutableStateFlow(
        OverlayUiState(
            hasPermission = OverlayPermissionHelper.hasOverlayPermission(context),
            config = store.load(),
        ),
    )
    internal val state = mutableState.asStateFlow()

    init {
        viewModelScope.launch {
            OverlayService.status.collectLatest { status ->
                val stored = withContext(dispatchers.io) { store.load() }
                mutableState.update {
                    it.copy(
                        hasPermission = OverlayPermissionHelper.hasOverlayPermission(context),
                        running = status.running,
                        starting = status.starting,
                        config = status.config ?: stored,
                        error = status.error,
                    )
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val loaded = withContext(dispatchers.io) { store.load() }
            mutableState.update {
                it.copy(
                    hasPermission = OverlayPermissionHelper.hasOverlayPermission(context),
                    config = if (it.running) it.config else loaded,
                )
            }
        }
    }

    fun toggleRunning(enable: Boolean, onNeedPermission: () -> Unit) {
        if (enable) {
            if (!OverlayPermissionHelper.hasOverlayPermission(context)) {
                mutableState.update { it.copy(hasPermission = false) }
                onNeedPermission()
                return
            }
            val cfg = mutableState.value.config.let {
                if (it.hasAnyVisibleField) it else it.copy(showFps = true)
            }
            OverlayService.start(context, cfg)
        } else {
            OverlayService.stop(context)
        }
    }

    fun selectCorner(corner: OverlayCorner) = mutateConfig { copy(corner = corner) }

    internal fun toggleMetric(field: OverlayMetricField) = mutateConfig {
        val toggled = when (field) {
            OverlayMetricField.FPS -> copy(showFps = !showFps)
            OverlayMetricField.BATTERY -> copy(showBattery = !showBattery)
            OverlayMetricField.MEMORY -> copy(showMemory = !showMemory)
            OverlayMetricField.TEMPERATURE -> copy(showTemperature = !showTemperature)
            OverlayMetricField.NETWORK -> copy(showNetwork = !showNetwork)
        }
        if (toggled.hasAnyVisibleField) toggled else this
    }

    fun selectInterval(millis: Long) = mutateConfig { copy(updateIntervalMillis = millis) }

    fun selectTextSize(sp: Float) = mutateConfig { copy(textSizeSp = sp) }

    fun selectTextColor(argb: Int) = mutateConfig { copy(textColorArgb = argb) }

    private fun mutateConfig(transform: OverlayConfig.() -> OverlayConfig) {
        val next = mutableState.value.config.transform().sanitized()
        if (next == mutableState.value.config) return
        viewModelScope.launch {
            val saved = withContext(dispatchers.io) {
                OverlayService.saveCorner(context, next.corner)
                store.save(next)
            }
            if (!saved) {
                mutableState.update {
                    it.copy(
                        error = context.getString(
                            R.string.actions_message_could_not_save_the_overlay_configuration_29,
                        ),
                    )
                }
                return@launch
            }
            mutableState.update { it.copy(config = next, error = null) }
            if (OverlayService.status.value.running) {
                OverlayService.updateConfig(context, next)
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming")
fun OverlayControlCard(
    modifier: Modifier = Modifier,
    viewModel: OverlayControlViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()

    OnResumeEffect(viewModel) { viewModel.refresh() }

    GbPanel(modifier = modifier, accent = if (state.running) BoosterGreen else BoosterCyan) {
        OverlayHeaderRow(context, state, viewModel)
        OverlayMetricsSelector(state.config, viewModel::toggleMetric)
        OverlayCornerSelector(state.config.corner, viewModel::selectCorner)
        OverlayStyleSelectors(state.config, viewModel)
        state.error?.takeIf { it.isNotBlank() }?.let { GbNotice(it, kind = GbNoticeKind.Warning) }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun OverlayHeaderRow(
    context: Context,
    state: OverlayUiState,
    viewModel: OverlayControlViewModel,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            GbSectionHeader(
                stringResource(R.string.screen_floating_monitor),
                stringResource(R.string.screen_readings_while_playing),
            )
            GbChoiceRow {
                GbBadge(
                    stringResource(if (state.running) R.string.common_on else R.string.common_off),
                    if (state.running) BoosterGreen else BoosterCyan,
                )
                GbBadge(
                    stringResource(
                        if (state.hasPermission) R.string.screen_permission_granted
                        else R.string.screen_overlay_permission_needed,
                    ),
                    if (state.hasPermission) BoosterGreen else BoosterAmber,
                )
            }
        }
        GbSwitch(
            checked = state.running,
            enabled = !state.starting,
            onCheckedChange = { enabled ->
                viewModel.toggleRunning(enabled) {
                    OverlayPermissionHelper.openPermissionSettings(context)
                }
            },
        )
    }
    if (!state.hasPermission) {
        GbButton(
            stringResource(R.string.screen_open_settings),
            { OverlayPermissionHelper.openPermissionSettings(context) },
            kind = GbButtonKind.Secondary,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun OverlayMetricsSelector(
    config: OverlayConfig,
    onToggle: (OverlayMetricField) -> Unit,
) {
    Text(stringResource(R.string.p6_overlay_metrics_title), style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(R.string.p6_overlay_metrics_hint),
        color = TextSecondary,
        style = MaterialTheme.typography.bodySmall,
    )
    GbChoiceRow {
        listOf(
            Triple(OverlayMetricField.FPS, config.showFps, R.string.common_fps),
            Triple(OverlayMetricField.BATTERY, config.showBattery, R.string.common_battery),
            Triple(OverlayMetricField.MEMORY, config.showMemory, R.string.p6_overlay_metric_ram),
            Triple(OverlayMetricField.TEMPERATURE, config.showTemperature, R.string.common_temperature),
            Triple(OverlayMetricField.NETWORK, config.showNetwork, R.string.p6_overlay_metric_ping),
        ).forEach { (field, active, labelRes) ->
            GbChip(
                selected = active,
                onClick = { onToggle(field) },
                label = { Text(stringResource(labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun OverlayCornerSelector(
    selected: OverlayCorner,
    onSelect: (OverlayCorner) -> Unit,
) {
    Text(stringResource(R.string.ui_overlay_position), style = MaterialTheme.typography.titleSmall)
    GbChoiceRow {
        listOf(
            R.string.screen_top_left to OverlayCorner.TOP_START,
            R.string.screen_top_right to OverlayCorner.TOP_END,
            R.string.screen_bottom_left to OverlayCorner.BOTTOM_START,
            R.string.screen_bottom_right to OverlayCorner.BOTTOM_END,
        ).forEach { (labelRes, corner) ->
            GbChip(
                selected = selected == corner,
                onClick = { onSelect(corner) },
                label = { Text(stringResource(labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun OverlayStyleSelectors(
    config: OverlayConfig,
    viewModel: OverlayControlViewModel,
) {
    Text(stringResource(R.string.p6_overlay_interval_title), style = MaterialTheme.typography.titleSmall)
    GbChoiceRow {
        listOf(
            500L to R.string.p6_overlay_interval_fast,
            1000L to R.string.p6_overlay_interval_normal,
            2000L to R.string.p6_overlay_interval_eco,
        ).forEach { (millis, labelRes) ->
            GbChip(
                selected = config.updateIntervalMillis == millis,
                onClick = { viewModel.selectInterval(millis) },
                label = { Text(stringResource(labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
    Text(stringResource(R.string.p6_overlay_text_size_title), style = MaterialTheme.typography.titleSmall)
    GbChoiceRow {
        listOf(10f, 12f, 14f, 16f).forEach { sp ->
            GbChip(
                selected = config.textSizeSp.toInt() == sp.toInt(),
                onClick = { viewModel.selectTextSize(sp) },
                label = { Text(stringResource(R.string.p6_overlay_sp_format, sp.toInt())) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
    Text(stringResource(R.string.p6_overlay_color_title), style = MaterialTheme.typography.titleSmall)
    GbChoiceRow {
        listOf(
            COLOR_ICE to R.string.p6_overlay_color_ice,
            COLOR_GREEN to R.string.p6_overlay_color_green,
            COLOR_CYAN to R.string.p6_overlay_color_cyan,
            COLOR_AMBER to R.string.p6_overlay_color_amber,
        ).forEach { (argb, labelRes) ->
            GbChip(
                selected = config.textColorArgb == argb,
                onClick = { viewModel.selectTextColor(argb) },
                label = { Text(stringResource(labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}
