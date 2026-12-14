package com.thapp.gamebooster.ui.games

import com.thapp.gamebooster.ui.theme.solidTint

import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.LruCache
import com.thapp.gamebooster.session.detection.MultiProfileScanner
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import com.thapp.gamebooster.ui.design.components.GbSwitchRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.OutlinedCard
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.thapp.gamebooster.ui.design.components.GbDialog
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.CyberCardElevated
import com.thapp.gamebooster.ui.theme.CyberSurface
import com.thapp.gamebooster.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.core.graphics.createBitmap
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import com.thapp.gamebooster.ui.design.components.GbDialogKind

private const val BANNER_ACCENT_TINT = 0.12f
private const val APP_ICON_SIZE_PX = 128
private const val APP_ICON_CACHE_KILOBYTES = 4 * 1024

private val appIconCache = object : LruCache<String, ImageBitmap>(APP_ICON_CACHE_KILOBYTES) {
    override fun sizeOf(key: String, value: ImageBitmap): Int =
        (value.width * value.height * 4 / 1024).coerceAtLeast(1)
}

@Composable
@Suppress("FunctionNaming", "LongMethod")
internal fun GameCard(
    game: InstalledGame,
    busy: Boolean,
    active: Boolean,
    neverOptimize: Boolean,
    foreground: Boolean,
    hasProfile: Boolean,
    actions: GameCardActions,
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, game.packageName) {
        value = withContext(Dispatchers.IO) { loadAppIconBitmap(context, game.packageName) }
    }
    GbPanel {
        Surface(shape = MaterialTheme.shapes.medium, color = CyberCardElevated) {
            Box(
                Modifier.fillMaxWidth().background(
                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                        listOf(
                            CyberCardElevated,
                            solidTint(CyberCardElevated, BoosterCyan, BANNER_ACCENT_TINT),
                            CyberCardElevated,
                        ),
                    ),
                ).padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                bitmap?.let {
                    Image(
                        it,
                        contentDescription = game.label,
                        modifier = Modifier.size(60.dp),
                        contentScale = ContentScale.Fit,
                    )
                } ?: GlyphIcon(BoosterGlyph.GAME, Modifier.size(32.dp))
            }
        }
        Text(game.label, style = MaterialTheme.typography.titleLarge)
        if (active || foreground) {
            GbChoiceRow {
                if (active) GbBadge(stringResource(R.string.ui_action_active_session_c8e62b), BoosterCyan)
                if (foreground) GbBadge(stringResource(R.string.games_in_foreground), BoosterGreen)
            }
        }
        Text(
            if (game.isManuallyAdded) stringResource(R.string.screen_added_manually) else stringResource(R
                .string.screen_installed_game),
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        GbButton(
            stringResource(R.string.ui_action_play_06d92a),
            actions.onPlay,
            enabled = !busy,
        )
        GbButton(
            stringResource(R.string.games_open_game),
            actions.onOpen,
            enabled = !busy,
            kind = GbButtonKind.Secondary,
        )
        GbButton(
            stringResource(R.string.games_profile),
            actions.onProfile,
            enabled = !busy,
            kind = GbButtonKind.Secondary,
        )
        GbSwitchRow(
            title = stringResource(R.string.games_never_optimize),
            subtitle = stringResource(R.string.games_never_optimize_hint),
            checked = neverOptimize,
            onCheckedChange = actions.onNeverOptimize,
            enabled = !busy,
        )
        if (hasProfile) {
            TextButton(actions.onDeleteProfile, enabled = !busy) {
                Text(stringResource(R.string.games_delete_profile), color = TextSecondary)
            }
        }
        if (game.isManuallyAdded) {
            TextButton(actions.onRemove, enabled = !busy) {
                Text(stringResource(R.string.ui_remove_from_collection), color = TextSecondary)
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun DeleteProfileDialog(game: InstalledGame, onIntent: (GamesContract.Intent) -> Unit) {
    GbDialog(
        kind = GbDialogKind.Destructive,
        title = stringResource(R.string.games_delete_profile_title),
        message = stringResource(R.string.games_delete_profile_message, game.label),
        confirmLabel = stringResource(R.string.games_delete_profile_confirm),
        dismissLabel = stringResource(R.string.common_cancel),
        onConfirm = { onIntent(GamesContract.Intent.ConfirmDeleteProfile) },
        onDismiss = { onIntent(GamesContract.Intent.DismissDeleteProfile) },
    )
}

@Composable
@Suppress("FunctionNaming")
internal fun ProfileScopeNotice(scope: MultiProfileScanner.ProfileScanResult) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GbChoiceRow {
            scope.profiles.forEach { profile ->
                GbBadge(profile.label, if (profile.isCurrentProfile) BoosterGreen else BoosterCyan)
            }
        }
        GbNotice(scope.limitation)
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun AddGameDialog(state: GamesContract.State, onIntent: (GamesContract.Intent) -> Unit) {
    var manual by rememberSaveable { mutableStateOf(false) }
    val close = { onIntent(GamesContract.Intent.DismissAddHiddenAppDialog) }
    Dialog(close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
                .padding(12.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .fillMaxHeight(.94f),
            shape = MaterialTheme.shapes.large,
            color = CyberSurface,
        ) {
            Column {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ui_add_game), style = MaterialTheme.typography.titleLarge)
                    GbButton(stringResource(R.string.ui_action_close_selector_20c0e2), close, kind = GbButtonKind.Secondary)
                }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "search") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.ui_choose_installed_app), color = TextSecondary)
                        OutlinedTextField(
                            value = state.hiddenAppSearchQuery,
                            onValueChange = { onIntent(GamesContract.Intent.UpdateHiddenAppSearchQuery(it)) },
                            label = { Text(stringResource(R.string.ui_search_app)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton({ manual = !manual }) {
                            Text(if (manual) stringResource(R.string.ui_hide_manual_entry) else stringResource(R
                                .string.ui_add_package))
                        }
                    }
                }
                if (manual) {
                    item(key = "manual") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = state.customPackageInput,
                                onValueChange = { onIntent(GamesContract.Intent.UpdateCustomPackageInput(it)) },
                                label = { Text(stringResource(R.string.ui_package_name)) },
                                placeholder = { Text(stringResource(R.string.ui_example_game_package)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GbButton(
                                stringResource(R.string.ui_action_add_this_package_7b7d44),
                                { onIntent(GamesContract.Intent.AddHiddenAppPackage(state.customPackageInput)) },
                                enabled = state.customPackageInput.contains("."),
                            )
                        }
                    }
                }
                if (state.hiddenNonGameApps.isEmpty()) {
                    item(key = "empty") {
                        GbNotice(stringResource(R.string.ui_action_no_apps_found_change_the_search_or_enter_a_24aa6c))
                    }
                }
                items(state.hiddenNonGameApps, key = { it.packageName }) { app ->
                    OutlinedCard(
                        onClick = { onIntent(GamesContract.Intent.AddHiddenAppPackage(app.packageName)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(app.label, style = MaterialTheme.typography.titleSmall)
                            Text(app.packageName, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                            Text(stringResource(R.string.ui_add_to_collection), color = BoosterCyan, style =
                                MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            }
        }
    }
}

private fun loadAppIconBitmap(
    context: Context,
    packageName: String,
): ImageBitmap? {
    appIconCache.get(packageName)?.let { return it }
    val bitmap = runCatching {
        val drawable: Drawable = context.packageManager.getApplicationIcon(packageName)
        val iconBitmap = createBitmap(APP_ICON_SIZE_PX, APP_ICON_SIZE_PX)
        val canvas = Canvas(iconBitmap)
        drawable.setBounds(0, 0, APP_ICON_SIZE_PX, APP_ICON_SIZE_PX)
        drawable.draw(canvas)
        iconBitmap.asImageBitmap()
    }.getOrNull()
    if (bitmap == null) return null
    return appIconCache.put(packageName, bitmap) ?: bitmap
}
