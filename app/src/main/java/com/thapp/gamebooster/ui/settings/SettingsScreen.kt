@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.settings

import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.theme.solidTint

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.layout.ScreenHeading
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.permissions.PermissionUiModel
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.CyberCardBg
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

private val CATEGORY_PANE_WIDTH = 280.dp
private const val SELECTED_ALPHA = 0.18f

@Composable
@Suppress("FunctionNaming")
fun SettingsScreen(
    state: SettingsUiState,
    permissions: List<PermissionUiModel>,
    twoPane: Boolean,
    actions: SettingsActions,
) {
    if (twoPane) {
        Row(Modifier.fillMaxSize()) {
            CategoryList(
                selected = state.selectedCategory,
                onSelect = { actions.onIntent(SettingsIntent.SelectCategory(it)) },
                modifier = Modifier.width(CATEGORY_PANE_WIDTH).fillMaxHeight(),
            )
            Box(Modifier.weight(1f)) {
                GbFeed(singleColumn = true) {
                    messageItem(state, actions)
                    settingsSection(state.selectedCategory, state, permissions, actions)
                }
            }
        }
    } else {
        GbFeed(singleColumn = true) {
            fullItem("heading") {
                ScreenHeading(
                    stringResource(R.string.app_name),
                    stringResource(R.string.shell_title_settings),
                    stringResource(R.string.settings_subtitle),
                )
            }
            messageItem(state, actions)
            fullItem("categories") {
                GbChoiceRow {
                    SettingsCategory.entries.forEach { category ->
                        GbChip(
                            selected = category == state.selectedCategory,
                            onClick = { actions.onIntent(SettingsIntent.SelectCategory(category)) },
                            label = { Text(stringResource(category.titleRes)) },
                        )
                    }
                }
            }
            settingsSection(state.selectedCategory, state, permissions, actions)
        }
    }
    SettingsDialogs(state, actions.onIntent)
}

private fun LazyGridScope.messageItem(
    state: SettingsUiState,
    actions: SettingsActions,
) {
    val message = state.message ?: return
    fullItem("message") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            GbNotice(
                when (message) {
                    is SettingsMessage.Res -> stringResource(message.id)
                    is SettingsMessage.Text -> message.value
                },
            )
            Text(
                stringResource(R.string.settings_dismiss),
                Modifier
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { actions.onIntent(SettingsIntent.DismissMessage) }
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                color = BoosterCyan,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun CategoryList(
    selected: SettingsCategory,
    onSelect: (SettingsCategory) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SettingsCategory.entries.forEach { category ->
            val isSelected = category == selected
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isSelected) solidTint(CyberCardBg, BoosterCyan, SELECTED_ALPHA) else CyberCardBg)
                    .clickable(role = Role.Tab) { onSelect(category) }
                    .semantics { this.selected = isSelected }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GlyphIcon(category.glyph, tint = if (isSelected) BoosterCyan else TextSecondary)
                Text(
                    stringResource(category.titleRes),
                    color = if (isSelected) BoosterCyan else TextPrimaryDark,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}
