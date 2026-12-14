package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import com.thapp.gamebooster.ui.theme.CyberCardElevated
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

/** Una cifra con su nombre y, si hace falta, una nota. Única tarjeta de métrica. */
@Composable
@Suppress("FunctionNaming")
fun GbMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    valueColor: Color = TextPrimaryDark,
) {
    Surface(modifier, shape = GbShapes.Medium, color = CyberCardElevated) {
        Column(
            Modifier.padding(Dimens.PanelPadding),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs),
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            Text(value, style = MaterialTheme.typography.titleLarge, color = valueColor)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TextSecondary) }
        }
    }
}

/**
 * Rejilla de métricas: tantas columnas como quepan (el ancho mínimo crece con la escala de fuente)
 * y todas las tarjetas de una fila con la misma altura.
 */
@Composable
@Suppress("FunctionNaming")
fun GbMetricGrid(
    tiles: List<@Composable (Modifier) -> Unit>,
    modifier: Modifier = Modifier,
    minTileWidth: Dp = Dimens.MetricTileMinWidth,
) {
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, Dimens.MetricFontScaleMax)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = (maxWidth / (minTileWidth * fontScale)).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.MetricGap)) {
            tiles.chunked(columns).forEach { row ->
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.MetricGap),
                ) {
                    row.forEach { tile -> tile(Modifier.weight(1f).fillMaxHeight()) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
