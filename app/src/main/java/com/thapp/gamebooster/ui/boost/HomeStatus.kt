@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.boost

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.theme.CyberCardElevated
import com.thapp.gamebooster.ui.theme.TextSecondary
import kotlinx.coroutines.flow.StateFlow

private const val MAX_FONT_SCALE = 1.45f

@Composable
@Suppress("FunctionNaming")
internal fun TileGrid(minTileWidth: Dp, tiles: List<@Composable (Modifier) -> Unit>) {
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, MAX_FONT_SCALE)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = (maxWidth / (minTileWidth * fontScale)).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            tiles.chunked(columns).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { tile -> tile(Modifier.weight(1f).fillMaxHeight()) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun StatusTile(label: String, value: String, detail: String?, modifier: Modifier = Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = CyberCardElevated) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
internal fun HomeLiveStatus(liveMetrics: StateFlow<BoostContract.LiveMetrics>) {
    val live by liveMetrics.collectAsStateWithLifecycle()
    val missing = stringResource(R.string.metric_missing)
    val missingDegrees = stringResource(R.string.metric_missing_degrees)
    val sensorUnavailable = stringResource(
        if (live.sensorsNeedPrivilege) R.string.home_sensor_needs_privilege else R.string.home_sensor_unavailable,
    )
    val tiles = listOf<@Composable (Modifier) -> Unit>(
        { modifier ->
            StatusTile(
                stringResource(R.string.common_temperature),
                live.liveTempCelsius?.let { stringResource(R.string.metric_degrees, it) } ?: missingDegrees,
                live.thermalStatusRes?.let { stringResource(it) },
                modifier,
            )
        },
        { modifier ->
            StatusTile(
                stringResource(R.string.home_metric_ram),
                live.liveRamUsedPercent?.let { stringResource(R.string.home_percent, it) } ?: missing,
                live.liveRamFreeMb?.let { stringResource(R.string.home_ram_free, it) },
                modifier,
            )
        },
        { modifier ->
            StatusTile(
                stringResource(R.string.home_metric_cpu),
                live.liveCpuTempC?.let { stringResource(R.string.metric_degrees, it) } ?: missingDegrees,
                if (live.liveCpuTempC == null) sensorUnavailable else null,
                modifier,
            )
        },
        { modifier ->
            StatusTile(
                stringResource(R.string.home_metric_gpu),
                live.liveGpuTempC?.let { stringResource(R.string.metric_degrees, it) } ?: missingDegrees,
                if (live.liveGpuTempC == null) sensorUnavailable else null,
                modifier,
            )
        },
        { modifier ->
            StatusTile(
                stringResource(R.string.common_fps),
                live.liveFps?.toString() ?: missing,
                if (live.liveFps == null) {
                    stringResource(
                        when (live.fpsUnavailable) {
                            BoostContract.FpsUnavailable.NO_GAME -> R.string.home_fps_no_game
                            BoostContract.FpsUnavailable.NEEDS_PRIVILEGE -> R.string.home_fps_needs_privilege
                            BoostContract.FpsUnavailable.MEASURING -> R.string.home_fps_measuring
                        },
                    )
                } else null,
                modifier,
            )
        },
        { modifier ->
            StatusTile(
                stringResource(R.string.common_battery),
                live.liveBatteryPercent?.let { stringResource(R.string.home_percent, it) } ?: missing,
                stringResource(
                    if (live.batteryCharging) R.string.home_battery_charging else R.string.home_battery_discharging,
                ),
                modifier,
            )
        },
        { modifier ->
            StatusTile(
                stringResource(R.string.home_metric_ping),
                live.pingMillis?.let { stringResource(R.string.home_ms, it) } ?: missing,
                if (live.pingMillis == null) {
                    stringResource(if (live.pingFailed) R.string.home_ping_failed else R.string.home_ping_measuring)
                } else null,
                modifier,
            )
        },
    )
    TileGrid(150.dp, tiles)
}
