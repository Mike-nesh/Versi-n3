@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.shell

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import com.thapp.gamebooster.ui.theme.CyberCardBg
import com.thapp.gamebooster.ui.theme.solidTint

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.navigation.BottomNavItem
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.CyberBlack
import com.thapp.gamebooster.ui.theme.TextSecondary

private const val SELECTED_FILL_ALPHA = 0.16f
private const val LABEL_MAX_FONT_SCALE = 1.3f
private const val LARGE_FONT_SCALE = 1.4f

@Composable
@Suppress("FunctionNaming")
fun ShellBottomBar(selectedRoute: String?, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), color = CyberBlack) {
        Column(Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(CyberCardBorder))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BottomNavItem.entries.forEach { item ->
                    NavEntry(item, item.route == selectedRoute, { onSelect(item.route) }, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming")
fun ShellRail(selectedRoute: String?, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val wide = LocalDensity.current.fontScale > LARGE_FONT_SCALE
    Surface(modifier.fillMaxHeight(), color = CyberBlack) {
        Row(Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))) {
            Column(
                Modifier
                    .width(if (wide) 124.dp else 96.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp)
                    .selectableGroup(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                BottomNavItem.entries.forEach { item ->
                    NavEntry(item, item.route == selectedRoute, { onSelect(item.route) }, Modifier.fillMaxWidth())
                }
            }
            Box(Modifier.fillMaxHeight().width(1.dp).background(CyberCardBorder))
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun NavEntry(item: BottomNavItem, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val color = if (selected) BoosterCyan else TextSecondary
    val density = LocalDensity.current
    val capped = Density(density.density, density.fontScale.coerceAtMost(LABEL_MAX_FONT_SCALE))
    CompositionLocalProvider(LocalDensity provides capped) {
        Column(
            modifier
                .clip(RoundedCornerShape(16.dp))
                .background(if (selected) solidTint(CyberCardBg, BoosterCyan, SELECTED_FILL_ALPHA) else CyberBlack)
                .selectable(selected, role = Role.Tab, onClick = onClick)
                .heightIn(min = 62.dp)
                .padding(horizontal = 2.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            GlyphIcon(item.glyph, tint = color)
            Text(
                stringResource(item.labelRes),
                color = color,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
