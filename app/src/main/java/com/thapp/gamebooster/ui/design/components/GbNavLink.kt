package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.Dimens

/**
 * Enlace en línea hacia la ventana dueña de una función («Abrir asistente ADB»). Es la única forma
 * de enlazar desde una ventana que solo resume. La Fase 4 le cambia el destino a `Destination`.
 */
@Composable
@Suppress("FunctionNaming")
fun GbNavLink(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .heightIn(min = Dimens.TouchTargetMin)
            .clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceXs),
    ) {
        Text(label, color = AccentBrand, style = MaterialTheme.typography.labelLarge)
        GlyphIcon(BoosterGlyph.ARROW, tint = AccentBrand)
    }
}
