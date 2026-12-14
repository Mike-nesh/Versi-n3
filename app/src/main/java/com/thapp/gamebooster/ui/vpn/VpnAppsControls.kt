package com.thapp.gamebooster.ui.vpn

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
@Composable
@Suppress("FunctionNaming", "LongParameterList")
internal fun VpnAppsToolbar(
    state: VpnContract.State,
    userCount: Int,
    systemCount: Int,
    displayedCount: Int,
    allVisibleEligible: Boolean,
    editable: Boolean,
    ruleFilter: VpnRuleFilter,
    onRuleFilterChange: (VpnRuleFilter) -> Unit,
    onRequestClearAll: () -> Unit,
    onIntent: (VpnContract.Intent) -> Unit,
) {
    GbPanel {
        GbSectionHeader(
            stringResource(R.string.p6_vpn_apps_section_title),
            stringResource(
                R.string.p6_vpn_apps_showing_count,
                displayedCount,
                state.configuredCapturedCount,
            ),
        )
        if (state.vpnActive && state.forwardingAvailable) {
            Text(
                stringResource(R.string.vpn_hybrid_editing_locked),
                color = com.thapp.gamebooster.ui.theme.BoosterAmber,
            )
            GbButton(
                label = stringResource(R.string.vpn_hybrid_stop_action),
                onClick = { onIntent(VpnContract.Intent.ToggleMasterVpn(false)) },
                kind = GbButtonKind.Secondary,
            )
        }
        VpnSearchField(state.searchQuery) {
            onIntent(VpnContract.Intent.UpdateSearch(it))
        }
        AdaptivePair(
            first = {
                GbButton(
                    label = stringResource(R.string.vpn_user_apps_tab, userCount),
                    onClick = { onIntent(VpnContract.Intent.SelectTab(VpnAppTab.USER)) },
                    kind = GbButtonKind.secondaryIf(state.selectedTab != VpnAppTab.USER),
                )
            },
            second = {
                GbButton(
                    label = stringResource(R.string.vpn_system_apps_tab, systemCount),
                    onClick = { onIntent(VpnContract.Intent.SelectTab(VpnAppTab.SYSTEM)) },
                    kind = GbButtonKind.secondaryIf(state.selectedTab != VpnAppTab.SYSTEM),
                )
            },
        )
        GbChoiceRow {
            VpnRuleFilter.entries.forEach { filter ->
                GbChip(
                    selected = ruleFilter == filter,
                    onClick = { onRuleFilterChange(filter) },
                    label = { Text(stringResource(filter.labelRes)) },
                )
            }
        }
        VpnBulkButtons(
            editable = editable,
            allVisibleEligible = allVisibleEligible,
            hasDisplayed = displayedCount > 0,
            hasBlocked = state.blockedPackages.isNotEmpty(),
            isAllFilter = ruleFilter == VpnRuleFilter.ALL,
            onRequestClearAll = onRequestClearAll,
            onIntent = onIntent,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VpnSearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        label = { Text(stringResource(R.string.vpn_search_apps)) },
        singleLine = true,
        leadingIcon = { GlyphIcon(BoosterGlyph.SEARCH) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                TextButton(onClick = { onQueryChange("") }) {
                    Text(stringResource(R.string.p6_clear_search))
                }
            }
        } else {
            null
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
@Suppress("FunctionNaming")
private fun VpnBulkButtons(
    editable: Boolean,
    allVisibleEligible: Boolean,
    hasDisplayed: Boolean,
    hasBlocked: Boolean,
    isAllFilter: Boolean,
    onRequestClearAll: () -> Unit,
    onIntent: (VpnContract.Intent) -> Unit,
) {
    AdaptivePair(
        first = {
            GbButton(
                label = stringResource(R.string.vpn_block_all_visible),
                onClick = { onIntent(VpnContract.Intent.BlockAllDisplayed) },
                kind = GbButtonKind.Secondary,
                enabled = editable && allVisibleEligible && isAllFilter,
            )
        },
        second = {
            GbButton(
                label = stringResource(R.string.vpn_allow_all_visible),
                onClick = { onIntent(VpnContract.Intent.AllowAllDisplayed) },
                kind = GbButtonKind.Secondary,
                enabled = editable && hasDisplayed && isAllFilter,
            )
        },
    )
    if (hasBlocked) {
        GbButton(
            label = stringResource(R.string.vpn_clear_all_blocks),
            onClick = onRequestClearAll,
            kind = GbButtonKind.Secondary,
            enabled = editable,
        )
    }
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
internal fun VpnDialogs(
    pendingDisclosure: PendingVpnDisclosure?,
    showClearConfirm: Boolean,
    onDismissDisclosure: () -> Unit,
    onConfirmDisclosure: (PendingVpnDisclosure) -> Unit,
    onDismissClear: () -> Unit,
    onConfirmClear: () -> Unit,
) {
    pendingDisclosure?.let { target ->
        AlertDialog(
            onDismissRequest = onDismissDisclosure,
            title = { Text(stringResource(R.string.vpn_local_disclosure_title)) },
            text = { Text(stringResource(R.string.vpn_local_disclosure_body)) },
            confirmButton = {
                TextButton(onClick = { onConfirmDisclosure(target) }) {
                    Text(stringResource(R.string.vpn_local_disclosure_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDisclosure) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = onDismissClear,
            title = { Text(stringResource(R.string.vpn_clear_all_confirm_title)) },
            text = { Text(stringResource(R.string.vpn_clear_all_confirm_body)) },
            confirmButton = {
                TextButton(onClick = onConfirmClear) {
                    Text(stringResource(R.string.vpn_clear_all_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissClear) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}
