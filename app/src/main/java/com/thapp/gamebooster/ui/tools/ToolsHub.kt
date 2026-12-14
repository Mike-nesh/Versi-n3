@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.tools

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.navigation.Destination
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGold
import com.thapp.gamebooster.ui.theme.BoosterPurple
import com.thapp.gamebooster.ui.theme.CyberBlack
import com.thapp.gamebooster.ui.theme.CyberCardBg
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.theme.solidTint

private const val SELECTED_FILL_TINT = 0.14f
private val PANE_WIDTH = 320.dp

enum class ToolDestination(
    val destination: Destination,
    @param:StringRes val descriptionRes: Int,
    val glyph: BoosterGlyph,
    val accent: Color,
) {
    ADB(Destination.ADB, R.string.shell_tool_adb_desc, BoosterGlyph.TERMINAL, BoosterCyan),
    MONITORING(Destination.MONITORING, R.string.shell_tool_monitoring_desc, BoosterGlyph.LAYERS, BoosterPurple),
    CATALOG(Destination.CATALOG, R.string.shell_tool_catalog_desc, BoosterGlyph.BOOST, BoosterGold),
    DIAGNOSTICS(Destination.DIAGNOSTICS, R.string.shell_tool_diagnostics_desc, BoosterGlyph.CHART, BoosterBlue),
    PERMISSIONS(Destination.PERMISSIONS, R.string.shell_tool_permissions_desc, BoosterGlyph.HASH, BoosterAmber),
    ;

    @get:StringRes
    val titleRes: Int get() = destination.titleRes
}

@Composable
@Suppress("FunctionNaming")
fun ToolRow(
    tool: ToolDestination,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    statusBadge: ToolStatusBadge? = null,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().semantics { this.selected = selected },
        shape = RoundedCornerShape(Dimens.CardCornerRadius),
        color = if (selected) solidTint(CyberCardBg, tool.accent, SELECTED_FILL_TINT) else CyberCardBg,
        border = BorderStroke(Dimens.CardBorderWidth, if (selected) tool.accent else CyberCardBorder),
    ) {
        Row(
            Modifier.heightIn(min = 72.dp).padding(Dimens.CardInnerPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpacingMedium),
        ) {
            GlyphIcon(tool.glyph, tint = tool.accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.SpacingXSmall)) {
                Text(
                    stringResource(tool.titleRes),
                    color = TextPrimaryDark,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(tool.descriptionRes),
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
                statusBadge?.let { badge ->
                    val label = when {
                        badge.arg1 != null && badge.arg2 != null ->
                            stringResource(badge.labelRes, badge.arg1, badge.arg2)
                        badge.arg1 != null -> stringResource(badge.labelRes, badge.arg1)
                        else -> stringResource(badge.labelRes)
                    }
                    GbBadge(label, badge.accent)
                }
            }
            GlyphIcon(BoosterGlyph.ARROW, tint = TextSecondary)
        }
    }
}

@Composable
@Suppress("FunctionNaming")
fun ToolsPane(
    selectedRoute: String?,
    onNavigate: (Destination) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ToolsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LazyColumn(
        modifier.width(PANE_WIDTH).fillMaxHeight().background(CyberBlack),
        contentPadding = PaddingValues(Dimens.CardSpacing),
        verticalArrangement = Arrangement.spacedBy(Dimens.CardSpacing),
    ) {
        items(ToolDestination.entries, key = { it.destination }) { tool ->
            ToolRow(
                tool = tool,
                selected = tool.destination.route == selectedRoute,
                onClick = { onNavigate(tool.destination) },
                statusBadge = state.statuses[tool],
            )
        }
    }
}
