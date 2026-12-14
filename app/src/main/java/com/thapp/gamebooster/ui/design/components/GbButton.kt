package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.CyberCardBg
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.CyberSurface
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.OnErrorDark
import com.thapp.gamebooster.ui.theme.StatusError
import com.thapp.gamebooster.ui.theme.TextDisabledDark
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.theme.Tint
import com.thapp.gamebooster.ui.theme.accentBorder
import com.thapp.gamebooster.ui.theme.accentFill
import com.thapp.gamebooster.ui.theme.solidTint

/** Jerarquía visual de un botón. Un rol = una variante. */
enum class GbButtonKind {
    /** Acción principal de la ventana (una por pantalla). */
    Primary,

    /** Acción secundaria con contorno. */
    Secondary,

    /** Acción de apoyo con relleno suave. */
    Tonal,

    /** Acción terciaria, sin contenedor. */
    Text,

    /** Acción que borra o no se puede deshacer. */
    Destructive,
    ;

    companion object {
        /** Atajo para estados que alternan entre principal y secundario. */
        fun secondaryIf(condition: Boolean): GbButtonKind = if (condition) Secondary else Primary
    }
}

enum class GbButtonSize { Regular, Compact }

@Composable
@Suppress("FunctionNaming", "LongMethod")
fun GbButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    kind: GbButtonKind = GbButtonKind.Primary,
    size: GbButtonSize = GbButtonSize.Regular,
) {
    val height = if (size == GbButtonSize.Regular) Dimens.ControlHeight else Dimens.ControlHeightCompact
    val sized = modifier.fillMaxWidth().heightIn(min = height)
    val shape = GbShapes.Control
    val padding = PaddingValues(horizontal = Dimens.SpaceLg, vertical = Dimens.SpaceMd)
    when (kind) {
        GbButtonKind.Primary ->
            Button(onClick = onClick, modifier = sized, enabled = enabled, shape = shape, contentPadding = padding) {
                GbButtonLabel(label)
            }
        GbButtonKind.Secondary -> {
            val borderTint = if (enabled) accentBorder(AccentBrand, Tint.BorderAccent) else CyberCardBorder
            OutlinedButton(
                onClick = onClick,
                modifier = sized,
                enabled = enabled,
                shape = shape,
                border = BorderStroke(Dimens.BorderThin, borderTint),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = CyberSurface,
                    contentColor = AccentBrand,
                    disabledContainerColor = CyberCardBg,
                    disabledContentColor = TextDisabledDark,
                ),
                contentPadding = padding,
            ) { GbButtonLabel(label) }
        }
        GbButtonKind.Tonal ->
            FilledTonalButton(
                onClick = onClick,
                modifier = sized,
                enabled = enabled,
                shape = shape,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = accentFill(AccentBrand, Tint.FillStrong),
                    contentColor = AccentBrand,
                    disabledContainerColor = CyberCardBg,
                    disabledContentColor = TextDisabledDark,
                ),
                contentPadding = padding,
            ) { GbButtonLabel(label) }
        GbButtonKind.Text ->
            TextButton(
                onClick = onClick,
                modifier = sized,
                enabled = enabled,
                shape = shape,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = AccentBrand,
                    disabledContentColor = TextDisabledDark,
                ),
                contentPadding = padding,
            ) { GbButtonLabel(label) }
        GbButtonKind.Destructive ->
            Button(
                onClick = onClick,
                modifier = sized,
                enabled = enabled,
                shape = shape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = StatusError,
                    contentColor = OnErrorDark,
                    disabledContainerColor = CyberCardBg,
                    disabledContentColor = TextDisabledDark,
                ),
                contentPadding = padding,
            ) { GbButtonLabel(label) }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun GbButtonLabel(label: String) {
    Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
}

/**
 * Botón circular con un glifo. `contentDescription` es obligatorio: sin texto visible,
 * el lector de pantalla solo conoce la acción por ella.
 */
@Composable
@Suppress("FunctionNaming")
fun GbIconButton(
    glyph: BoosterGlyph,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    tint: Color = AccentBrand,
) {
    val fill = if (selected) solidTint(CyberCardBg, tint, Tint.FillStrong) else CyberSurface
    val glyphTint = when {
        !enabled -> TextDisabledDark
        selected -> tint
        else -> TextSecondary
    }
    Box(
        modifier
            .size(Dimens.TouchTargetMin)
            .clip(CircleShape)
            .background(fill)
            .semantics {
                this.contentDescription = contentDescription
                this.selected = selected
            }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, tint = glyphTint) }
}
