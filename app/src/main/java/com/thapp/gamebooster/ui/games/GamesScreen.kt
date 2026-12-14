package com.thapp.gamebooster.ui.games

import com.thapp.gamebooster.ui.navigation.Destination
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.thapp.gamebooster.ui.profiles.GameProfilePanel
import com.thapp.gamebooster.ui.profiles.ProfilesActions
import com.thapp.gamebooster.ui.profiles.ProfilesContract
import com.thapp.gamebooster.ui.profiles.ProfilesViewModel
import com.thapp.gamebooster.ui.theme.AccentVip
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.CyberSurface
import com.thapp.gamebooster.ui.theme.Dimens
import androidx.compose.ui.res.pluralStringResource

import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbHero
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.layout.ScreenHeading
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import kotlinx.coroutines.launch
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope

private const val LEFT_PANE_WEIGHT = 1.1f
private const val RIGHT_PANE_WEIGHT = 0.9f
private const val DIALOG_HEIGHT_FRACTION = 0.94f

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun GamesRoute(
    onNavigate: (Destination) -> Unit,
    twoPane: Boolean = false,
    viewModel: GamesViewModel = hiltViewModel(),
    profilesViewModel: ProfilesViewModel = hiltViewModel(),
) {
    val onOpenAdbWireless: () -> Unit = { onNavigate(Destination.ADB) }
    val onOpenVpn: () -> Unit = { onNavigate(Destination.NETWORK) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val profileState by profilesViewModel.uiState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var profileDialogOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.uiEffect.collect { effect ->
            if (effect is GamesContract.Effect.LaunchGamePackage) {
                val launch = context.packageManager.getLaunchIntentForPackage(effect.packageName)
                val started = launch != null &&
                    runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
                if (!started) viewModel.onIntent(GamesContract.Intent.GameLaunchFailed(effect.packageName))
            }
        }
    }

    val openProfileForPackage: (String) -> Unit = { packageName ->
        val label = state.displayedGames.firstOrNull { it.packageName == packageName }?.label ?: packageName
        scope.launch {
            if (viewModel.selectForBoost(packageName, label) && !twoPane) {
                profileDialogOpen = true
            }
        }
    }
    val openSelectedProfile: () -> Unit = {
        if (!twoPane) profileDialogOpen = true
    }
    val profileActions = remember(onOpenAdbWireless, onOpenVpn) {
        ProfilesActions(
            onOpenGames = { profileDialogOpen = false },
            onOpenAdb = {
                profileDialogOpen = false
                onOpenAdbWireless()
            },
            onOpenVpn = {
                profileDialogOpen = false
                onOpenVpn()
            },
        )
    }
    val selectedGame = state.allApps.firstOrNull { it.packageName == profileState.selectedProfile.packageName }
    val playSelected: (() -> Unit)? = selectedGame?.let { game ->
        {
            profileDialogOpen = false
            viewModel.onIntent(GamesContract.Intent.StartSessionAndLaunch(game))
        }
    }

    if (!twoPane && profileDialogOpen) {
        GameProfileDialog(
            state = profileState,
            onIntent = profilesViewModel::onIntent,
            actions = profileActions,
            onPlaySelected = playSelected,
            onDismiss = { profileDialogOpen = false },
        )
    }

    if (twoPane) {
        Row(Modifier.fillMaxSize()) {
            GamesScreen(
                state = state,
                onIntent = viewModel::onIntent,
                onOpenProfile = openProfileForPackage,
                onOpenProfiles = openSelectedProfile,
                modifier = Modifier.weight(LEFT_PANE_WEIGHT).fillMaxHeight(),
            )
            Box(Modifier.fillMaxHeight().width(Dimens.CardBorderWidth).background(CyberCardBorder))
            LazyColumn(
                Modifier.weight(RIGHT_PANE_WEIGHT).fillMaxHeight(),
                contentPadding = PaddingValues(Dimens.CardInnerPadding),
                verticalArrangement = Arrangement.spacedBy(Dimens.CardSpacing),
            ) {
                item(key = "profile_panel") {
                    GameProfilePanel(
                        state = profileState,
                        onIntent = profilesViewModel::onIntent,
                        actions = profileActions,
                        onPlaySelected = playSelected,
                    )
                }
            }
        }
    } else {
        GamesScreen(
            state = state,
            onIntent = viewModel::onIntent,
            onOpenProfile = openProfileForPackage,
            onOpenProfiles = openSelectedProfile,
        )
    }
}

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun GamesScreen(
    state: GamesContract.State,
    onIntent: (GamesContract.Intent) -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenProfiles: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.showAddHiddenAppDialog) AddGameDialog(state, onIntent)
    state.deleteProfileTarget?.let { DeleteProfileDialog(it, onIntent) }
    GbFeed(modifier, minCardWidth = 240.dp) {
        fullItem("heading") {
            ScreenHeading(
                stringResource(R.string.ui_action_your_collection_bab724),
                stringResource(R.string.ui_action_game_library_f9743a),
                stringResource(R.string.ui_action_choose_a_game_and_prepare_your_settings_se_51ea77),
            )
        }
        fullItem("search") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = { onIntent(GamesContract.Intent.UpdateSearchQuery(it)) },
                    label = { Text(stringResource(R.string.ui_search_game)) },
                    singleLine = true,
                    leadingIcon = { GlyphIcon(BoosterGlyph.SEARCH) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                )
                AdaptivePair(
                    first = {
                        GbButton(
                            stringResource(R.string.ui_action_add_manually_71ac5f),
                            { onIntent(GamesContract.Intent.OpenAddHiddenAppDialog) },
                        )
                    },
                    second = {
                        GbButton(stringResource(R.string.ui_action_profile_manager_4a107c), onOpenProfiles,
                            kind = GbButtonKind.Secondary)
                    },
                )
                if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                GbChoiceRow {
                    GbBadge(pluralStringResource(R.plurals.ui_action_1_s_installed_titles_411eff, state
                        .displayedGames.size, state.displayedGames.size))
                    TextButton(
                        onClick = { onIntent(GamesContract.Intent.Refresh) },
                        enabled = !state.isLoading,
                    ) {
                        Text(stringResource(R.string.ui_refresh_library), color = BoosterCyan)
                    }
                }
            }
        }
        state.profileScope?.let { scope -> fullItem("scope") { ProfileScopeNotice(scope) } }
        if (state.activeSessionPackage != null) {
            fullItem("active") {
                GbHero(accent = AccentVip) {
                    GbChoiceRow {
                        GbBadge(stringResource(R.string.ui_action_active_session_c8e62b), BoosterGreen)
                    }
                    Text(
                        state.displayedGames.firstOrNull { it.packageName == state.activeSessionPackage }?.label
                            ?: state.activeSessionPackage,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    GbButton(
                        stringResource(R.string.ui_action_end_session_and_restore_settings_f812f1),
                        { onIntent(GamesContract.Intent.StopActiveSession) },
                        kind = GbButtonKind.Secondary,
                    )
                }
            }
        }
        state.statusMessage?.let { fullItem("status") { GbNotice(it) } }
        if (state.displayedGames.isEmpty() && !state.isLoading) {
            fullItem("empty") {
                GbPanel {
                    GlyphIcon(BoosterGlyph.GAME, Modifier.size(40.dp))
                    GbSectionHeader(
                        if (state.searchQuery.isBlank()) stringResource(R.string
                            .screen_collection_empty) else stringResource(R.string.screen_no_matches),
                        if (state.searchQuery.isBlank()) {
                            stringResource(R.string.screen_collection_hint)
                        } else {
                            stringResource(R.string.screen_search_hint)
                        },
                    )
                    GbButton(
                        stringResource(R.string.ui_action_select_a_game_45b066),
                        { onIntent(GamesContract.Intent.OpenAddHiddenAppDialog) },
                    )
                }
            }
        }
        items(state.displayedGames, key = { it.packageName }) { game ->
            GameCard(
                game = game,
                busy = state.isLoading,
                active = state.activeSessionPackage == game.packageName,
                neverOptimize = game.packageName in state.neverOptimizePackages,
                foreground = state.foregroundGamePackage == game.packageName,
                hasProfile = game.packageName in state.profilePackages,
                actions = GameCardActions(
                    onPlay = { onIntent(GamesContract.Intent.StartSessionAndLaunch(game)) },
                    onOpen = { onIntent(GamesContract.Intent.OpenGame(game.packageName)) },
                    onProfile = { onOpenProfile(game.packageName) },
                    onNeverOptimize = { onIntent(GamesContract.Intent.SetNeverOptimize(game.packageName, it)) },
                    onDeleteProfile = { onIntent(GamesContract.Intent.RequestDeleteProfile(game)) },
                    onRemove = {
                        onIntent(GamesContract.Intent.RemoveManualGamePackage(game.packageName))
                    },
                ),
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun GameProfileDialog(
    state: ProfilesContract.State,
    onIntent: (ProfilesContract.Intent) -> Unit,
    actions: ProfilesActions,
    onPlaySelected: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
                .padding(Dimens.CardSpacing)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .fillMaxHeight(DIALOG_HEIGHT_FRACTION),
            shape = MaterialTheme.shapes.large,
            color = CyberSurface,
        ) {
            Column {
                Column(Modifier.padding(Dimens.CardInnerPadding)) {
                    GbButton(stringResource(R.string.ui_action_close_selector_20c0e2), onDismiss, kind = GbButtonKind.Secondary)
                }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(Dimens.CardInnerPadding),
                verticalArrangement = Arrangement.spacedBy(Dimens.CardSpacing),
            ) {
                item(key = "editor") {
                    GameProfilePanel(
                        state = state,
                        onIntent = onIntent,
                        actions = actions,
                        onPlaySelected = onPlaySelected,
                    )
                }
            }
            }
        }
    }
}
