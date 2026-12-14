package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.thapp.gamebooster.ui.design.layout.isCompactWidth
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.CyberCardBg
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.Tint
import com.thapp.gamebooster.ui.theme.accentBorder
import com.thapp.gamebooster.ui.theme.accentFill

/** Contenedor estándar de una sección. `accent` solo tiñe el borde. */
@Composable
@Suppress("FunctionNaming")
fun GbPanel(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val padding = if (isCompactWidth()) Dimens.PanelPaddingCompact else Dimens.PanelPadding
    val borderColor = accent?.let { accentBorder(it, Tint.BorderMedium) } ?: CyberCardBorder
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = GbShapes.Panel,
        color = CyberCardBg,
        contentColor = TextPrimaryDark,
        border = BorderStroke(Dimens.BorderThin, borderColor),
    ) {
        Column(
            Modifier.padding(padding),
            verticalArrangement = Arrangement.spacedBy(Dimens.PanelSpacing),
            content = content,
        )
    }
}

/** Panel destacado de arriba de una ventana: estado o resumen. Uno por ventana. */
@Composable
@Suppress("FunctionNaming")
fun GbHero(
    modifier: Modifier = Modifier,
    accent: Color = AccentBrand,
    content: @Composable ColumnScope.() -> Unit,
) {
    val padding = if (isCompactWidth()) Dimens.PanelPaddingCompact else Dimens.PanelPadding
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = GbShapes.Panel,
        color = accentFill(accent, Tint.FillSubtle),
        contentColor = TextPrimaryDark,
        border = BorderStroke(Dimens.BorderEmphasis, accentBorder(accent, Tint.BorderMedium)),
    ) {
        Column(
            Modifier.padding(padding),
            verticalArrangement = Arrangement.spacedBy(Dimens.PanelSpacing),
            content = content,
        )
    }
}
