@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.design.visual

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.Dimens

enum class BoosterGlyph {
    BOOST, GAME, SETTINGS, PROFILE, SHIELD, VIP, CHART, BACK, ARROW, SEARCH, PLUS,
    HOME, GRID, GIFT, USER, TERMINAL, HASH, LAYERS, GLOBE, CHECK,
}

@Composable

@Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")
fun GlyphIcon(glyph: BoosterGlyph, modifier: Modifier = Modifier, tint: Color = BoosterCyan) {
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl && glyph in setOf(BoosterGlyph.BACK,
        BoosterGlyph.ARROW)
    Canvas(modifier.size(Dimens.IconLg).graphicsLayer { scaleX = if (mirrored) -1f else 1f }) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            fun line(x: Float, y: Float, x2: Float, y2: Float) = drawLine(tint, Offset(x, y), Offset(x2, y2),
                1.8f, StrokeCap.Round)
            fun circle(x: Float, y: Float, r: Float) = drawCircle(tint, r, Offset(x, y), style = Stroke(1.8f))
            when (glyph) {
                BoosterGlyph.HOME -> {
                    drawPath(Path().apply {
                        moveTo(3f, 11f); lineTo(12f, 3f); lineTo(21f, 11f)
                        lineTo(19f, 11f); lineTo(19f, 21f); lineTo(5f, 21f)
                        lineTo(5f, 11f); close()
                    }, tint, style = Stroke(1.8f))
                    line(10f, 21f, 10f, 15f); line(10f, 15f, 14f, 15f); line(14f, 15f, 14f, 21f)
                }
                BoosterGlyph.GRID -> {
                    for (x in listOf(3f, 13f)) for (y in listOf(3f, 13f)) {
                        drawRoundRect(tint, Offset(x, y), Size(8f, 8f),
                            CornerRadius(2f), style = Stroke(1.7f))
                    }
                }
                BoosterGlyph.GIFT -> {
                    drawRoundRect(tint, Offset(3f, 9f), Size(18f, 12f),
                        CornerRadius(2f), style = Stroke(1.8f))
                    line(12f, 9f, 12f, 21f); line(3f, 13f, 21f, 13f)
                    circle(9f, 6.7f, 2.5f); circle(15f, 6.7f, 2.5f)
                }
                BoosterGlyph.USER -> {
                    circle(12f, 8f, 4f)
                    drawArc(tint, 190f, 160f, false, Offset(4f, 13f),
                        Size(16f, 16f), style = Stroke(1.8f))
                }
                BoosterGlyph.TERMINAL -> {
                    drawRoundRect(tint, Offset(2f, 4f), Size(20f, 16f),
                        CornerRadius(2f), style = Stroke(1.8f))
                    line(6f, 9f, 9f, 12f); line(9f, 12f, 6f, 15f)
                    line(12f, 15f, 18f, 15f)
                }
                BoosterGlyph.GLOBE -> {
                    circle(12f, 12f, 9f); line(3f, 12f, 21f, 12f)
                    drawOval(tint, Offset(7.5f, 3f), Size(9f, 18f), style = Stroke(1.8f))
                }
                BoosterGlyph.HASH -> {
                    line(9f, 3f, 7f, 21f); line(17f, 3f, 15f, 21f)
                    line(3f, 9f, 21f, 9f); line(3f, 16f, 21f, 16f)
                }
                BoosterGlyph.LAYERS -> {
                    fun diamond(top: Float, bottom: Float) {
                        drawPath(Path().apply {
                            moveTo(12f, top); lineTo(21f, (top + bottom) / 2f)
                            lineTo(12f, bottom); lineTo(3f, (top + bottom) / 2f); close()
                        }, tint, style = Stroke(1.7f))
                    }
                    diamond(3f, 11f); diamond(9f, 17f); diamond(14f, 22f)
                }
                BoosterGlyph.BOOST -> drawPath(Path().apply { moveTo(14f, 2f); lineTo(4f, 14f); lineTo(11f,
                    14f); lineTo(10f, 22f); lineTo(20f, 10f); lineTo(13f, 10f); close() }, tint, style = Stroke(1.8f))
                BoosterGlyph.GAME -> {
                    drawRoundRect(tint, Offset(2f, 6f), Size(20f, 13f), CornerRadius(5f), style = Stroke(1.8f))
                    line(5f, 12f, 11f, 12f); line(8f, 9f, 8f, 15f)
                    drawCircle(tint, 1.2f, Offset(16f, 11f)); drawCircle(tint, 1.2f, Offset(19f, 14f))
                }
                BoosterGlyph.SETTINGS, BoosterGlyph.PROFILE -> {
                    line(4f, 6f, 20f, 6f); line(4f, 12f, 20f, 12f); line(4f, 18f, 20f, 18f)
                    drawCircle(tint, 2.5f, Offset(9f, 6f)); drawCircle(tint, 2.5f, Offset(16f, 12f));
                        drawCircle(tint, 2.5f, Offset(7f, 18f))
                }
                BoosterGlyph.SHIELD -> {
                    drawPath(Path().apply { moveTo(12f, 2f); lineTo(21f, 6f); lineTo(19f, 16f); lineTo(12f,
                        22f); lineTo(5f, 16f); lineTo(3f, 6f); close() }, tint, style = Stroke(1.8f))
                    line(8f, 12f, 11f, 15f); line(11f, 15f, 16f, 9f)
                }
                BoosterGlyph.VIP -> {
                    drawPath(Path().apply { moveTo(3f, 6f); lineTo(7f, 11f); lineTo(12f, 3f); lineTo(17f, 11f);
                        lineTo(21f, 6f); lineTo(19f, 18f); lineTo(5f, 18f); close() }, tint, style = Stroke(1.8f))
                    line(6f, 21f, 18f, 21f)
                }
                BoosterGlyph.CHART -> { line(5f, 19f, 5f, 12f); line(12f, 19f, 12f, 5f); line(19f, 19f, 19f, 9f) }
                BoosterGlyph.BACK -> { line(19f, 12f, 5f, 12f); line(5f, 12f, 11f, 6f); line(5f, 12f, 11f, 18f) }
                BoosterGlyph.ARROW -> { line(9f, 6f, 15f, 12f); line(15f, 12f, 9f, 18f) }
                BoosterGlyph.SEARCH -> { circle(10f, 10f, 6f); line(15f, 15f, 21f, 21f) }
                BoosterGlyph.PLUS -> { line(5f, 12f, 19f, 12f); line(12f, 5f, 12f, 19f) }
                BoosterGlyph.CHECK -> { line(5f, 13f, 10f, 18f); line(10f, 18f, 19f, 7f) }
            }
        }
    }
}
