package com.thapp.gamebooster.ui.profiles

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R
import com.thapp.gamebooster.session.profile.GameProfile
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.theme.BoosterPurple
import com.thapp.gamebooster.ui.theme.TextSecondary
import kotlin.math.abs

private const val REFRESH_LOW_HZ = 60f
private const val REFRESH_BALANCED_HZ = 90f
private const val REFRESH_HIGH_HZ = 120f
private const val REFRESH_TOLERANCE_HZ = 1f
private const val FPS_LOW = 30
private const val FPS_BALANCED = 60
private const val FPS_HIGH = 90
private const val FPS_ULTRA = 120
private const val RESOLUTION_NATIVE = 100
private const val RESOLUTION_BALANCED = 85
private const val RESOLUTION_PERFORMANCE = 75

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun ProfileGraphicsSection(
    profile: GameProfile,
    capabilities: ProfileCapabilities?,
    actions: ProfilesActions,
    onIntent: (ProfilesContract.Intent) -> Unit,
) {
    val modeAllowed = capabilities?.gameMode.isSelectable()
    val refreshAllowed = capabilities?.refresh.isSelectable()
    val resolutionAllowed = capabilities?.resolution.isSelectable()
    val rates = listOf(REFRESH_LOW_HZ, REFRESH_BALANCED_HZ, REFRESH_HIGH_HZ).filter { hz ->
        capabilities?.refreshRatesHz?.any { abs(it - hz) < REFRESH_TOLERANCE_HZ } ?: true
    }
    GbPanel {
        Text(stringResource(R.string.ui_frames_resolution), style = MaterialTheme.typography.titleLarge)
        GbBadge(stringResource(R.string.ui_action_requires_shell_or_root_vip_93d821), BoosterPurple)

        Text(stringResource(R.string.ui_requested_game_mode), style = MaterialTheme.typography.titleSmall)
        GbChoiceRow {
            GameProfile.GameMode.entries.forEach { mode ->
                GbChip(
                    selected = profile.gameMode == mode,
                    onClick = { onIntent(ProfilesContract.Intent.SetGameMode(mode)) },
                    label = {
                        Text(
                            stringResource(
                                if (mode == GameProfile.GameMode.BATTERY) R.string.ui_battery_mode
                                else R.string.ui_performance_mode,
                            ),
                        )
                    },
                    enabled = modeAllowed,
                )
            }
        }
        SupportNote(capabilities?.gameMode, actions.onOpenAdb)

        Text(stringResource(R.string.ui_preferred_refresh_hz), style = MaterialTheme.typography.titleSmall)
        GbChoiceRow {
            GbChip(
                selected = profile.preferredRefreshRateHz == null,
                onClick = { onIntent(ProfilesContract.Intent.SetPreferredRefreshRate(null)) },
                label = { Text(stringResource(R.string.ui_unchanged)) },
            )
            rates.forEach { hz ->
                GbChip(
                    selected = profile.preferredRefreshRateHz == hz,
                    onClick = { onIntent(ProfilesContract.Intent.SetPreferredRefreshRate(hz)) },
                    label = { Text(stringResource(R.string.ui_action_1_s_hz_648ee5, hz.toInt())) },
                    enabled = refreshAllowed,
                )
            }
        }
        SupportNote(capabilities?.refresh, actions.onOpenAdb)

        Text(stringResource(R.string.ui_requested_fps_limit), style = MaterialTheme.typography.titleSmall)
        GbChoiceRow {
            GbChip(
                selected = profile.targetFps == null,
                onClick = { onIntent(ProfilesContract.Intent.SetTargetFps(null)) },
                label = { Text(stringResource(R.string.ui_no_extra_limit)) },
            )
            listOf(FPS_LOW, FPS_BALANCED, FPS_HIGH, FPS_ULTRA).forEach { fps ->
                GbChip(
                    selected = profile.targetFps == fps,
                    onClick = { onIntent(ProfilesContract.Intent.SetTargetFps(fps)) },
                    label = { Text(stringResource(R.string.ui_action_1_s_fps_1e285c, fps)) },
                    enabled = resolutionAllowed,
                )
            }
        }

        Text(stringResource(R.string.ui_game_resolution), style = MaterialTheme.typography.titleSmall)
        GbChoiceRow {
            listOf(RESOLUTION_NATIVE, RESOLUTION_BALANCED, RESOLUTION_PERFORMANCE).forEach { scale ->
                GbChip(
                    selected = (profile.preferredResolution ?: "100%") == "$scale%",
                    onClick = {
                        val percent = if (scale == RESOLUTION_NATIVE) null else scale
                        onIntent(ProfilesContract.Intent.SetResolutionScale(percent))
                    },
                    label = {
                        Text(
                            if (scale == RESOLUTION_NATIVE) stringResource(R.string.ui_original_scale)
                            else stringResource(R.string.ui_scale_percent, scale),
                        )
                    },
                    enabled = scale == RESOLUTION_NATIVE || resolutionAllowed,
                )
            }
        }
        SupportNote(capabilities?.resolution, actions.onOpenAdb)
        Text(
            stringResource(R.string.ui_resolution_tradeoff),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
