package com.thapp.gamebooster.ui.boost

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.boost.catalog.ActionLevelFilter
import com.thapp.gamebooster.ui.boost.catalog.CatalogActionItem
import com.thapp.gamebooster.ui.boost.components.FunctionRow
import com.thapp.gamebooster.ui.boost.components.FunctionRowCallbacks
import com.thapp.gamebooster.ui.boost.components.FunctionRowEnvironment
import com.thapp.gamebooster.ui.design.components.GbReportCard
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.layout.fullItem
private const val MAX_RECENT_OPERATION_REPORTS = 5

internal fun LazyGridScope.boostCatalogFilters(
    query: String,
    onQueryChanged: (String) -> Unit,
    selectedFilter: ActionLevelFilter,
    onFilterChanged: (ActionLevelFilter) -> Unit,
) {
    fullItem("filters") {
        CatalogFilters(
            query = query,
            onQueryChanged = onQueryChanged,
            selectedFilter = selectedFilter,
            onFilterChanged = onFilterChanged,
        )
    }
}

internal fun LazyGridScope.boostCatalogItems(
    actions: List<CatalogActionItem>,
    state: BoostContract.State,
    hasGame: Boolean,
    navigation: BoostNavigation,
    onIntent: (BoostContract.Intent) -> Unit,
) {
    if (actions.isEmpty()) {
        fullItem("no_tools") {
            GbNotice(
                stringResource(
                    R.string.ui_action_no_tools_match_that_name_try_another_searc_2a9e30,
                ),
            )
        }
    }
    items(actions, key = { "action_${it.number}" }, contentType = { "catalog_action" }) { item ->
        val callbacks = remember(item, hasGame, navigation, onIntent) {
            FunctionRowCallbacks(
                onExecute = { value, confirmed ->
                    onIntent(
                        BoostContract.Intent.ExecuteCatalogAction(
                            item.number,
                            value,
                            confirmed,
                        ),
                    )
                },
                onTurnOff = {
                    onIntent(BoostContract.Intent.TurnOffAction(item.number))
                },
                onLockedClick = navigation.onOpenVip,
                onResolveRequirement = {
                    if (!hasGame && item.requiresGame) {
                        navigation.onOpenGames()
                    } else {
                        navigation.onOpenPermissions()
                    }
                },
            )
        }
        FunctionRow(
            item = item,
            environment = FunctionRowEnvironment(
                report = state.actionReportsByNumber[item.number],
                pendingRecovery = item.number in state.activeActionNumbers,
                released = item.number in state.releasedActionNumbers,
                isWorking = state.isWorking,
                working = state.workingActionNumber == item.number,
                vipUnlocked = state.vipUnlocked,
                enabled = hasGame || !item.requiresGame,
                activeMode = state.activeAuthorizationMode,
                rootReady = state.rootReady,
                shellReady = state.shellReady,
                supportedRefreshRates = state.supportedRefreshRates,
                refreshInEffect = item.number in state.refreshNumbersInEffect,
            ),
            callbacks = callbacks,
        )
    }
}

internal fun LazyGridScope.boostRecentReports(state: BoostContract.State) {
    items(
        state.reports.take(MAX_RECENT_OPERATION_REPORTS),
        key = { "${it.operationId}_${it.action}" },
    ) { report ->
        GbReportCard(report)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun CatalogFilters(
    query: String,
    onQueryChanged: (String) -> Unit,
    selectedFilter: ActionLevelFilter,
    onFilterChanged: (ActionLevelFilter) -> Unit,
) {
    GbPanel {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChanged,
            label = { Text(stringResource(R.string.ui_search_tool)) },
            singleLine = true,
            leadingIcon = { GlyphIcon(BoosterGlyph.SEARCH) },
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        )
        GbChoiceRow {
            ActionLevelFilter.entries.forEach { level ->
                GbChip(
                    selected = selectedFilter == level,
                    onClick = { onFilterChanged(level) },
                    label = { Text(stringResource(level.labelRes)) },
                )
            }
        }
    }
}
