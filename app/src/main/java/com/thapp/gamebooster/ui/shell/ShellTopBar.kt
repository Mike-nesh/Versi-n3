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
import com.thapp.gamebooster.ui.theme.CyberSurface
import com.thapp.gamebooster.ui.theme.solidTint

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGold
import com.thapp.gamebooster.ui.theme.CyberBlack
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.ModeNormalGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

private const val SELECTED_FILL_ALPHA = 0.18f
private const val LOGO_FILL_ALPHA = 0.14f

data class TopBarSpec(
    @param:StringRes val titleRes: Int,
    val isHome: Boolean,
    val settingsSelected: Boolean,
)

class TopBarActions(val onBack: () -> Unit, val onSettings: () -> Unit)

@Composable
@Suppress("FunctionNaming")
fun ShellTopBar(
    spec: TopBarSpec,
    state: ShellContract.State,
    actions: TopBarActions,
    modifier: Modifier = Modifier,
) {
    Surface(modifier.fillMaxWidth(), color = CyberBlack) {
        Column(Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            BarRow(spec, state, actions)
            Box(Modifier.fillMaxWidth().height(1.dp).background(CyberCardBorder))
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun BarRow(spec: TopBarSpec, state: ShellContract.State, actions: TopBarActions) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (spec.isHome) {
            Spacer(Modifier.width(8.dp))
            BrandLogo()
        } else {
            BarButton(BoosterGlyph.BACK, stringResource(R.string.common_back), false, actions.onBack)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(spec.titleRes),
                color = TextPrimaryDark,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (spec.isHome) ModeBadges(state)
        }
        BarButton(
            BoosterGlyph.SETTINGS,
            stringResource(R.string.shell_title_settings),
            spec.settingsSelected,
            actions.onSettings,
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun BrandLogo() {
    Box(
        Modifier
        .size(40.dp)
        .clip(RoundedCornerShape(12.dp))
        .background(solidTint(CyberCardBg, BoosterCyan, LOGO_FILL_ALPHA)),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(BoosterGlyph.BOOST, tint = BoosterCyan) }
}

@Composable
@Suppress("FunctionNaming")
private fun ModeBadges(state: ShellContract.State) {
    val (label, color) = when (state.mode) {
        ShellContract.Mode.ROOT -> stringResource(R.string.diagnostic_root) to ModeRootRed
        ShellContract.Mode.ADB -> stringResource(R.string.shell_mode_adb) to BoosterBlue
        ShellContract.Mode.NORMAL -> stringResource(R.string.diagnostic_normal) to ModeNormalGreen
    }
    val vipLabel = stringResource(R.string.shell_mode_vip)
    val spoken = if (state.vipActive) "$label, $vipLabel" else label
    val description = stringResource(R.string.shell_mode_description, spoken)
    Row(
        Modifier.clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        GbBadge(label, color)
        if (state.vipActive) GbBadge(vipLabel, BoosterGold)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun BarButton(glyph: BoosterGlyph, description: String, selected: Boolean, onClick: () -> Unit) {
    val fill: Color = if (selected) solidTint(CyberCardBg, BoosterCyan, SELECTED_FILL_ALPHA) else CyberSurface
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(fill)
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, tint = if (selected) BoosterCyan else TextSecondary) }
}
