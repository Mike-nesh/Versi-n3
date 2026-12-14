@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.components.GbDialog
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.design.components.GbDialogKind

@Composable
@Suppress("FunctionNaming")
fun WhitelistSection(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    GbPanel(accent = BoosterCyan) {
        Text(stringResource(R.string.settings_protected_title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.settings_protected_count, state.protectedAppCount),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            stringResource(R.string.settings_whitelist_hint),
            color = TextSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
        GbButton(
            stringResource(R.string.settings_whitelist_add),
            { onIntent(SettingsIntent.OpenWhitelistPicker) },
            enabled = !state.whitelistBusy,
        )
    }
    GbPanel {
        Text(stringResource(R.string.settings_whitelist_mine_title), style = MaterialTheme.typography.titleMedium)
        if (state.whitelistApps.isEmpty()) {
            Text(
                stringResource(R.string.settings_whitelist_empty),
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            state.whitelistApps.forEach { app ->
                WhitelistRow(app, !state.whitelistBusy, onIntent)
            }
            GbButton(
                stringResource(R.string.settings_whitelist_clear),
                { onIntent(SettingsIntent.AskClearWhitelist) },
                enabled = !state.whitelistBusy,
                kind = GbButtonKind.Secondary,
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun WhitelistRow(app: WhitelistApp, enabled: Boolean, onIntent: (SettingsIntent) -> Unit) {
    val removeDescription = stringResource(R.string.settings_whitelist_remove_app, app.label)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(app.label, color = TextPrimaryDark, style = MaterialTheme.typography.bodyLarge)
            if (app.label != app.packageName) {
                Text(app.packageName, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
            }
        }
        TextButton(
            onClick = { onIntent(SettingsIntent.RemoveWhitelistApp(app.packageName)) },
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = removeDescription },
        ) {
            Text(stringResource(R.string.settings_whitelist_remove))
        }
    }
}

@Composable
@Suppress("FunctionNaming")
fun WhitelistDialogs(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    if (state.whitelistPickerOpen) {
        WhitelistPickerDialog(state, onIntent)
    }
    if (state.whitelistClearConfirmOpen) {
        GbDialog(
            kind = GbDialogKind.Destructive,
            title = stringResource(R.string.settings_whitelist_clear_title),
            message = stringResource(R.string.settings_whitelist_clear_body),
            confirmLabel = stringResource(R.string.settings_whitelist_clear_confirm),
            dismissLabel = stringResource(R.string.common_cancel),
            onConfirm = { onIntent(SettingsIntent.ConfirmClearWhitelist) },
            onDismiss = { onIntent(SettingsIntent.DismissClearWhitelist) },
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun WhitelistPickerDialog(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    val query = state.whitelistQuery.trim()
    val apps = state.whitelistCandidates.filter {
        query.isEmpty() || it.label.contains(query, ignoreCase = true) ||
            it.packageName.contains(query, ignoreCase = true)
    }
    AlertDialog(
        onDismissRequest = { onIntent(SettingsIntent.CloseWhitelistPicker) },
        title = { Text(stringResource(R.string.settings_whitelist_picker_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.whitelistQuery,
                    onValueChange = { onIntent(SettingsIntent.UpdateWhitelistQuery(it)) },
                    label = { Text(stringResource(R.string.settings_whitelist_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                when {
                    state.whitelistCandidatesLoading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.settings_whitelist_loading), color = TextSecondary)
                    }
                    apps.isEmpty() -> Text(stringResource(R.string.settings_whitelist_no_match), color = TextSecondary)
                    else -> LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(apps, key = { it.packageName }) { app ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable(enabled = !state.whitelistBusy) {
                                        onIntent(SettingsIntent.AddWhitelistApp(app.packageName))
                                    }
                                    .padding(vertical = 8.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(app.label, color = TextPrimaryDark, style = MaterialTheme.typography.titleMedium)
                                Text(app.packageName, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onIntent(SettingsIntent.CloseWhitelistPicker) }) {
                Text(stringResource(R.string.common_done))
            }
        },
    )
}
