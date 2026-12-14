package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

/** Encabezado de sección dentro de una ventana (el de la ventana es `ScreenHeading`). */
@Composable
@Suppress("FunctionNaming")
fun GbSectionHeader(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Dimens.SectionHeadingGap)) {
        Text(
            title,
            color = TextPrimaryDark,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        subtitle?.let { Text(it, color = TextSecondary, style = MaterialTheme.typography.bodyMedium) }
    }
}

/**
 * Sección plegable (la sección «Avanzado» va siempre al final y plegada). Recuerda su estado
 * al girar la pantalla.
 */
@Composable
@Suppress("FunctionNaming")
fun GbExpandable(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val actionLabel = stringResource(if (expanded) R.string.common_hide else R.string.common_show)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.PanelSpacing)) {
        GbListRow(
            title = title,
            subtitle = subtitle,
            onClick = { expanded = !expanded },
            trailing = {
                GlyphIcon(
                    BoosterGlyph.ARROW,
                    Modifier.rotate(if (expanded) Dimens.ChevronExpandedDegrees else 0f),
                    tint = TextSecondary,
                )
            },
            onClickLabel = actionLabel,
        )
        if (expanded) content()
    }
}

/** Etiqueta «Mostrar / Ocultar» de una cabecera plegable. */
@Composable
@Suppress("FunctionNaming")
fun GbExpandLabel(expanded: Boolean) {
    Text(
        stringResource(if (expanded) R.string.common_hide else R.string.common_show),
        color = AccentBrand,
        style = MaterialTheme.typography.labelMedium,
    )
}
