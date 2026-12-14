package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.TextDisabledDark
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

/**
 * Fila estándar: icono · título y subtítulo · final (valor, interruptor, flecha o botón).
 * Con `onClick` toda la fila es el objetivo táctil.
 */
@Composable
@Suppress("FunctionNaming")
fun GbListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val clickable = if (onClick != null) {
        Modifier.clickable(enabled = enabled, onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.RowHeight)
            .then(clickable)
            .padding(horizontal = Dimens.SpaceSm, vertical = Dimens.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMd),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
            Text(
                title,
                color = if (enabled) TextPrimaryDark else TextDisabledDark,
                style = MaterialTheme.typography.titleSmall,
            )
            subtitle?.let { Text(it, color = TextSecondary, style = MaterialTheme.typography.bodySmall) }
        }
        value?.let {
            Text(
                it,
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.End,
            )
        }
        trailing?.invoke()
    }
}

/** Fila que lleva a otra ventana; la flecha se espeja sola en idiomas de derecha a izquierda. */
@Composable
@Suppress("FunctionNaming")
fun GbNavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    GbListRow(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        value = value,
        enabled = enabled,
        onClick = onClick,
        leading = leading,
        trailing = { GlyphIcon(BoosterGlyph.ARROW, tint = TextSecondary) },
    )
}
