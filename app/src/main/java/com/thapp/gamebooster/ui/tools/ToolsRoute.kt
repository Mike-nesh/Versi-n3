package com.thapp.gamebooster.ui.tools

import com.thapp.gamebooster.ui.navigation.Destination
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

@Composable
@Suppress("FunctionNaming")
fun ToolsRoute(
    twoPane: Boolean,
    onNavigate: (Destination) -> Unit,
    viewModel: ToolsViewModel = hiltViewModel(),
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.onIntent(ToolsIntent.Refresh)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    if (twoPane) {
        ToolsEmptyDetail()
        return
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    GbFeed(minCardWidth = 340.dp) {
        fullItem("tools_header") {
            GbSectionHeader(
                title = stringResource(R.string.neon_nav_tools),
                subtitle = stringResource(R.string.shell_tools_subtitle),
            )
        }
        items(ToolDestination.entries, key = { it.destination }) { tool ->
            ToolRow(
                tool = tool,
                selected = false,
                onClick = { onNavigate(tool.destination) },
                statusBadge = state.statuses[tool],
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun ToolsEmptyDetail() {
    Box(Modifier.fillMaxSize().padding(Dimens.SpacingXLarge), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.SpacingSmall),
        ) {
            GlyphIcon(BoosterGlyph.GRID, tint = TextSecondary)
            Text(
                stringResource(R.string.shell_tools_select),
                color = TextPrimaryDark,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                stringResource(R.string.shell_tools_select_hint),
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}
