package com.thapp.gamebooster.ui.legal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.legal.LegalPolicyState
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun PrivacyTermsDialog(
    legalState: LegalPolicyState,
    mandatoryGate: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var checked by rememberSaveable(
        legalState.currentVersion.versionCode,
        legalState.currentVersion.versionName,
    ) { mutableStateOf(legalState.isCurrentVersionAccepted) }

    val versionName = legalState.currentVersion.versionName
    val versionCode = legalState.currentVersion.versionCode

    AlertDialog(
        onDismissRequest = { if (!mandatoryGate) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !mandatoryGate,
            dismissOnClickOutside = !mandatoryGate,
        ),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(R.string.legal_privacy_terms_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimaryDark,
                )
                GbChoiceRow {
                    GbBadge(
                        stringResource(R.string.legal_version_badge, versionName, versionCode),
                        BoosterCyan,
                    )
                    GbBadge(
                        stringResource(R.string.legal_zero_data_badge),
                        BoosterGreen,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (legalState.needsUpdateReconfirmation && !legalState.isCurrentVersionAccepted) {
                    GbNotice(
                        stringResource(R.string.legal_update_notice, versionName, versionCode),
                        kind = GbNoticeKind.Warning,
                    )
                }
                GbChoiceRow {
                    GbChip(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        label = { Text(stringResource(R.string.legal_tab_privacy)) },
                    )
                    GbChip(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        label = { Text(stringResource(R.string.legal_tab_terms)) },
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (selectedTab == 0) {
                        LegalClause(
                            title = stringResource(R.string.legal_privacy_section_1_title),
                            body = stringResource(R.string.legal_privacy_section_1_body),
                        )
                        LegalClause(
                            title = stringResource(R.string.legal_privacy_section_2_title),
                            body = stringResource(R.string.legal_privacy_section_2_body),
                        )
                        LegalClause(
                            title = stringResource(R.string.legal_privacy_section_3_title),
                            body = stringResource(R.string.legal_privacy_section_3_body),
                        )
                        LegalClause(
                            title = stringResource(R.string.legal_privacy_section_4_title),
                            body = stringResource(
                                R.string.legal_privacy_section_4_body,
                                versionName,
                                versionCode,
                            ),
                        )
                    } else {
                        LegalClause(
                            title = stringResource(R.string.legal_terms_section_1_title),
                            body = stringResource(R.string.legal_terms_section_1_body),
                        )
                        LegalClause(
                            title = stringResource(R.string.legal_terms_section_2_title),
                            body = stringResource(R.string.legal_terms_section_2_body),
                        )
                        LegalClause(
                            title = stringResource(R.string.legal_terms_section_3_title),
                            body = stringResource(
                                R.string.legal_terms_section_3_body,
                                versionName,
                                versionCode,
                            ),
                        )
                    }
                }
                if (mandatoryGate || !legalState.isCurrentVersionAccepted) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { checked = !checked }
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = { checked = it })
                        Text(
                            text = stringResource(
                                R.string.legal_accept_checkbox,
                                versionName,
                                versionCode,
                            ),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimaryDark,
                        )
                    }
                } else {
                    GbBadge(
                        stringResource(R.string.legal_status_accepted_for, versionName, versionCode),
                        BoosterGreen,
                    )
                }
            }
        },
        confirmButton = {
            if (mandatoryGate || !legalState.isCurrentVersionAccepted) {
                androidx.compose.material3.Button(onClick = onAccept, enabled = checked) {
                    Text(stringResource(R.string.legal_accept_continue))
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.settings_close))
                }
            }
        },
        dismissButton = {
            if (mandatoryGate) {
                TextButton(onClick = onDecline) {
                    Text(stringResource(R.string.legal_decline_exit))
                }
            } else if (!legalState.isCurrentVersionAccepted) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.settings_close))
                }
            }
        },
    )
}

@Composable
@Suppress("FunctionNaming")
private fun LegalClause(title: String, body: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = BoosterCyan,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
    }
}
