@file:Suppress("MagicNumber", "MatchingDeclarationName")

package com.thapp.gamebooster.ui.boost

import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.engines.guard.PostOptimizeGuardState
import com.thapp.gamebooster.infrastructure.system_apis.LoopbackVpnFirewallService
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.games.InstalledGame
import com.thapp.gamebooster.ui.profiles.DEFAULT_PROFILE_PACKAGE_NAME
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.CyberCardElevated
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.ModeNormalGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private const val SHELF_LIMIT = 10
private const val ONBOARDING_GAMES_PREVIEW = 4
private const val ICON_PIXELS = 96
private const val HOME_ICON_CACHE_MAX = 64

private val homeGameIconCache = LruCache<String, ImageBitmap>(HOME_ICON_CACHE_MAX)

@Suppress("LongParameterList")
internal class HomeActions(
    val onIntent: (BoostContract.Intent) -> Unit,
    val openGames: () -> Unit,
    val openVpn: () -> Unit,
    val openAdb: () -> Unit,
    val openProfiles: () -> Unit,
    val openPermissions: () -> Unit,
    val openVip: () -> Unit,
    val selectGame: (InstalledGame) -> Unit,
    val onRestoreSnapshot: () -> Unit,
)

internal fun LazyGridScope.homeSections(
    state: BoostContract.State,
    liveMetrics: StateFlow<BoostContract.LiveMetrics>,
    games: List<InstalledGame>,
    gamesLoading: Boolean,
    actions: HomeActions,
) {
    val hasGame = state.packageName != DEFAULT_PROFILE_PACKAGE_NAME
    if (state.statusMessage.isNotBlank()) fullItem("home_message") { GbNotice(state.statusMessage) }
    if (!state.onboardingCompleted) {
        fullItem("home_onboarding") { WelcomeOnboardingCard(state, games, gamesLoading, actions) }
    }
    fullItem("home_optimize") {
        OptimizeCard(
            state,
            hasGame,
            OptimizeActions(
                actions.onIntent,
                actions.openGames,
                actions.openProfiles,
                actions.openAdb,
                actions.openVip,
                actions.onRestoreSnapshot,
            ),
        )
    }
    if (state.postOptimizeGuard is PostOptimizeGuardState.Active ||
        state.postOptimizeGuard is PostOptimizeGuardState.RollbackExecuted) {
        fullItem("home_guard") { PostOptimizeGuardCard(state.postOptimizeGuard, actions.onIntent) }
    }
    fullItem("home_status") {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.CardSpacing)) {
            GbSectionHeader(stringResource(R.string.home_status_title))
            HomeLiveStatus(liveMetrics)
        }
    }
    fullItem("home_quick") {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.CardSpacing)) {
            GbSectionHeader(stringResource(R.string.home_quick_title))
            QuickAccess(state, actions)
        }
    }
    fullItem("home_games") { GamesShelf(games, gamesLoading, state.packageName, actions) }
}

@Composable
@Suppress("FunctionNaming", "LongMethod")
private fun WelcomeOnboardingCard(
    state: BoostContract.State,
    games: List<InstalledGame>,
    gamesLoading: Boolean,
    actions: HomeActions,
) {
    val (modeLabelRes, modeColor) = when (state.activeAuthorizationMode) {
        AuthorizationMode.ROOT_DIRECT -> R.string.diagnostic_root to ModeRootRed
        AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> R.string.shell_mode_adb to BoosterBlue
        AuthorizationMode.NORMAL, AuthorizationMode.UNAVAILABLE -> R.string.diagnostic_normal to ModeNormalGreen
    }
    GbPanel(accent = BoosterCyan) {
        GbSectionHeader(
            stringResource(R.string.home_welcome_title),
            stringResource(R.string.home_welcome_subtitle),
        )
        Text(stringResource(R.string.home_welcome_step_mode), style = MaterialTheme.typography.titleSmall)
        GbChoiceRow {
            GbBadge(stringResource(modeLabelRes), modeColor)
            GbButton(
                stringResource(R.string.common_open_adb_assistant),
                actions.openAdb,
                kind = GbButtonKind.Secondary,
            )
        }
        Text(stringResource(R.string.home_welcome_step_permissions), style = MaterialTheme.typography.titleSmall)
        GbChoiceRow {
            GbBadge(
                stringResource(
                    if (state.hasUsagePermission) R.string.home_perm_usage_ok else R.string.home_perm_usage_needed,
                ),
                if (state.hasUsagePermission) BoosterGreen else BoosterAmber,
            )
            GbBadge(
                stringResource(
                    if (state.hasOverlayPermission) R.string.home_perm_overlay_ok
                    else R.string.home_perm_overlay_needed,
                ),
                if (state.hasOverlayPermission) BoosterGreen else BoosterAmber,
            )
        }
        GbButton(
            stringResource(R.string.home_welcome_open_permissions),
            actions.openPermissions,
            kind = GbButtonKind.Secondary,
        )
        Text(stringResource(R.string.home_welcome_step_game), style = MaterialTheme.typography.titleSmall)
        when {
            gamesLoading -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = BoosterCyan)
            games.isEmpty() -> Text(
                stringResource(R.string.home_games_empty),
                color = TextSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
            else -> GbChoiceRow {
                games.take(ONBOARDING_GAMES_PREVIEW).forEach { game ->
                    GbChip(
                        selected = game.packageName == state.packageName,
                        onClick = { actions.selectGame(game) },
                        label = { Text(game.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
        GbButton(
            stringResource(R.string.home_welcome_start),
            { actions.onIntent(BoostContract.Intent.CompleteOnboarding) },
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun QuickAccess(state: BoostContract.State, actions: HomeActions) {
    val vpnRunning by remember {
        LoopbackVpnFirewallService.status.map { it.running }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = LoopbackVpnFirewallService.status.value.running)
    val on = stringResource(R.string.common_on)
    val off = stringResource(R.string.common_off)
    TileGrid(
        150.dp,
        listOf<@Composable (Modifier) -> Unit>(
            { modifier ->
                QuickTile(
                    BoosterGlyph.SHIELD,
                    stringResource(R.string.home_quick_firewall),
                    if (vpnRunning) on else off,
                    vpnRunning,
                    actions.openVpn,
                    modifier,
                )
            },
            { modifier ->
                QuickTile(
                    BoosterGlyph.GLOBE,
                    stringResource(R.string.home_quick_dns),
                    stringResource(R.string.home_quick_dns_hint),
                    false,
                    actions.openVpn,
                    modifier,
                )
            },
            { modifier ->
                QuickTile(
                    BoosterGlyph.LAYERS,
                    stringResource(R.string.home_quick_overlay),
                    if (state.overlayRunning) on else off,
                    state.overlayRunning,
                    { actions.onIntent(BoostContract.Intent.ToggleOverlay) },
                    modifier,
                )
            },
            { modifier ->
                QuickTile(
                    BoosterGlyph.TERMINAL,
                    stringResource(R.string.home_quick_adb),
                    stringResource(if (state.shellReady) R.string.home_adb_ready else R.string.home_adb_not_ready),
                    state.shellReady,
                    actions.openAdb,
                    modifier,
                )
            },
        ),
    )
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun QuickTile(
    glyph: BoosterGlyph,
    title: String,
    detail: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 96.dp),
        shape = RoundedCornerShape(Dimens.CardCornerRadius),
        color = CyberCardElevated,
        border = BorderStroke(Dimens.CardBorderWidth, if (active) BoosterGreen else CyberCardBorder),
    ) {
        Column(
            Modifier.padding(Dimens.CardInnerPadding),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall),
        ) {
            GlyphIcon(glyph, tint = if (active) BoosterGreen else BoosterCyan)
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                detail,
                color = if (active) BoosterGreen else TextSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun GamesShelf(
    games: List<InstalledGame>,
    gamesLoading: Boolean,
    selectedPackage: String,
    actions: HomeActions,
) {
    GbPanel {
        Text(
            stringResource(R.string.home_games_title, games.size),
            style = MaterialTheme.typography.titleMedium,
        )
        when {
            gamesLoading -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = BoosterCyan)
            games.isEmpty() -> Text(
                stringResource(R.string.home_games_empty),
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            else -> Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingMedium),
            ) {
                games.take(SHELF_LIMIT).forEach { game ->
                    GameShortcut(game, game.packageName == selectedPackage) { actions.selectGame(game) }
                }
            }
        }
        GbButton(stringResource(R.string.home_games_see_all), actions.openGames, kind = GbButtonKind.Secondary)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun GameShortcut(game: InstalledGame, selected: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val cached = homeGameIconCache.get(game.packageName)
    val icon by produceState(initialValue = cached, game.packageName) {
        value = homeGameIconCache.get(game.packageName)
        if (value == null) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    context.packageManager.getApplicationIcon(game.packageName)
                        .toBitmap(width = ICON_PIXELS, height = ICON_PIXELS).asImageBitmap()
                }.getOrNull()
            }
            if (loaded != null) {
                homeGameIconCache.put(game.packageName, loaded)
                value = loaded
            }
        }
    }
    Column(
        Modifier.width(72.dp).heightIn(min = Dimens.TouchTargetMin).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall),
    ) {
        Surface(
            modifier = Modifier.size(56.dp),
            shape = RoundedCornerShape(Dimens.SpacingMedium),
            color = CyberCardElevated,
            border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) BoosterCyan else CyberCardBorder),
        ) {
            val bitmap = icon
            if (bitmap != null) {
                Image(bitmap, contentDescription = game.label, Modifier.size(56.dp), contentScale = ContentScale.Fit)
            } else {
                Box(contentAlignment = Alignment.Center) { GlyphIcon(BoosterGlyph.GAME) }
            }
        }
        Text(
            game.label,
            color = if (selected) BoosterCyan else TextPrimaryDark,
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
