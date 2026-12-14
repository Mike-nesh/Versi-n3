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
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.components.GbDialog
import com.thapp.gamebooster.ui.legal.PrivacyTermsDialog
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.design.components.GbDialogKind

@Composable
@Suppress("FunctionNaming")
fun SettingsDialogs(state: SettingsUiState, onIntent: (SettingsIntent) -> Unit) {
    if (state.languagePickerOpen) {
        LanguagePickerDialog(state.languageQuery, state.activeLanguageTag, onIntent)
    }
    state.pendingLanguageTag?.let { tag ->
        LanguageConfirmDialog(AppLanguages.displayName(tag), state.languageAdLoading, onIntent)
    }
    if (state.rollbackConfirmOpen) {
        GbDialog(
            kind = GbDialogKind.Destructive,
            title = stringResource(R.string.settings_rollback_confirm_title),
            message = stringResource(R.string.settings_rollback_confirm_body),
            confirmLabel = stringResource(R.string.settings_rollback_action),
            dismissLabel = stringResource(R.string.common_cancel),
            onConfirm = { onIntent(SettingsIntent.ConfirmRollback) },
            onDismiss = { onIntent(SettingsIntent.DismissRollback) },
        )
    }
    WhitelistDialogs(state, onIntent)
    if (state.legalDialogOpen) {
        PrivacyTermsDialog(
            legalState = state.legalState,
            mandatoryGate = false,
            onAccept = { onIntent(SettingsIntent.AcceptLegalTerms) },
            onDecline = { onIntent(SettingsIntent.CloseLegalDialog) },
            onDismiss = { onIntent(SettingsIntent.CloseLegalDialog) },
        )
    }
}

@Composable
@Suppress("FunctionNaming", "LongMethod")
private fun LanguagePickerDialog(query: String, activeTag: String, onIntent: (SettingsIntent) -> Unit) {
    val languages = AppLanguages.selectable.filter {
        query.isBlank() || it.displayName.contains(query.trim(), ignoreCase = true) ||
            it.tag.contains(query.trim(), ignoreCase = true)
    }
    AlertDialog(
        onDismissRequest = { onIntent(SettingsIntent.CloseLanguagePicker) },
        title = { Text(stringResource(R.string.settings_language_picker_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { onIntent(SettingsIntent.UpdateLanguageQuery(it)) },
                    label = { Text(stringResource(R.string.settings_language_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (languages.isEmpty()) {
                    Text(stringResource(R.string.settings_language_no_match), color = TextSecondary)
                } else {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(languages, key = { it.tag }) { language ->
                            val active = language.tag == activeTag
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable { onIntent(SettingsIntent.SelectLanguage(language.tag)) }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    language.displayName,
                                    color = if (active) BoosterCyan else TextPrimaryDark,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                if (active) {
                                    Text(
                                        stringResource(R.string.settings_language_current),
                                        color = BoosterCyan,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onIntent(SettingsIntent.CloseLanguagePicker) }) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
@Suppress("FunctionNaming")
private fun LanguageConfirmDialog(languageName: String, loading: Boolean, onIntent: (SettingsIntent) -> Unit) {
    AlertDialog(
        onDismissRequest = { onIntent(SettingsIntent.CancelLanguageChange) },
        title = { Text(stringResource(R.string.settings_language_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_language_confirm_body, languageName))
                if (loading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.settings_language_ad_loading), color = TextSecondary)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onIntent(SettingsIntent.ConfirmLanguageChange) }, enabled = !loading) {
                Text(stringResource(R.string.settings_language_watch_ad))
            }
        },
        dismissButton = {
            TextButton(onClick = { onIntent(SettingsIntent.CancelLanguageChange) }, enabled = !loading) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}
