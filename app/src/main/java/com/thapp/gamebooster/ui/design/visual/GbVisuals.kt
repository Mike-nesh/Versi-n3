@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.design.visual

import com.thapp.gamebooster.ui.theme.CyberBlack
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.LocalReduceAnimations
import com.thapp.gamebooster.ui.theme.Motion
import com.thapp.gamebooster.ui.theme.Tint
import com.thapp.gamebooster.ui.theme.accentBorder
import com.thapp.gamebooster.ui.theme.accentFill
import com.thapp.gamebooster.ui.theme.avatarAccent
import com.thapp.gamebooster.ui.theme.solidTint

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.theme.BoosterBlue
import java.text.NumberFormat
import com.thapp.gamebooster.ui.design.layout.LocalDeviceProfile
import com.thapp.gamebooster.ui.design.layout.PerformanceTier

@Composable
@Suppress("FunctionNaming")
fun ShieldHero(active: Boolean, accent: Color, modifier: Modifier = Modifier) {
    val tier = LocalDeviceProfile.current.tier
    val reduceMotion = tier == PerformanceTier.LITE || LocalReduceAnimations.current
    val pulse = if (active && !reduceMotion) {
        rememberInfiniteTransition(label = "shield").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = Motion.pulse(),
            label = "pulse",
        )
    } else {
        null
    }
    Canvas(modifier.size(Dimens.HeroGraphicSize)) {
        val c = center
        val base = size.minDimension / 2f
        val p = pulse?.value ?: 0f
        if (pulse != null) {
            for (i in 0..1) {
                val q = (p + i * .5f) % 1f
                drawCircle(
                    solidTint(CyberBlack, accent, (1f - q) * Tint.ShieldPulse),
                    base * (.62f + .38f * q),
                    c,
                    style = Stroke(2.5f),
                )
            }
        }
        val glowLevel = if (active) Tint.ShieldGlowActive else Tint.ShieldGlowIdle
        val ringLevel = if (active) Tint.ShieldRingActive else Tint.ShieldRingIdle
        val fillLevel = if (active) Tint.ShieldFillActive else Tint.ShieldFillIdle
        val glowStops = listOf(solidTint(CyberBlack, accent, glowLevel), CyberBlack)
        drawCircle(Brush.radialGradient(glowStops, c, base), radius = base, center = c)
        drawCircle(solidTint(CyberBlack, accent, ringLevel), base * .62f, c, style = Stroke(5f))
        val s = base * 0.62f
        val shield = Path().apply {
            moveTo(c.x, c.y - .5f * s)
            lineTo(c.x + .42f * s, c.y - .34f * s)
            cubicTo(c.x + .42f * s, c.y + .10f * s, c.x + .30f * s, c.y + .32f * s, c.x, c.y + .50f * s)
            cubicTo(c.x - .30f * s, c.y + .32f * s, c.x - .42f * s, c.y + .10f * s, c.x - .42f * s, c.y - .34f * s)
            close()
        }
        drawPath(shield, solidTint(CyberBlack, accent, fillLevel))
        drawPath(shield, accent, style = Stroke(4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        val mark = Path().apply {
            if (active) {
                moveTo(c.x - .18f * s, c.y + .02f * s)
                lineTo(c.x - .04f * s, c.y + .17f * s)
                lineTo(c.x + .20f * s, c.y - .14f * s)
            } else {
                moveTo(c.x - .16f * s, c.y + .02f * s)
                lineTo(c.x + .16f * s, c.y + .02f * s)
            }
        }
        drawPath(mark, accent, style = Stroke(5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
@Suppress("FunctionNaming")
fun GbCounter(value: Long, label: String, color: Color, modifier: Modifier = Modifier) {
    val tier = LocalDeviceProfile.current.tier
    val reduceMotion = tier == PerformanceTier.LITE || LocalReduceAnimations.current
    val shown by animateIntAsState(
        targetValue = value.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        animationSpec = if (reduceMotion) snap() else Motion.count(),
        label = "counter",
    )
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            NumberFormat.getIntegerInstance().format(shown),
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = color,
        )
        Text(label, style = MaterialTheme.typography.labelLarge, color = TextSecondary, textAlign = TextAlign.Center)
    }
}

@Composable
@Suppress("FunctionNaming")
fun GbStat(label: String, value: String, modifier: Modifier = Modifier, accent: Color = BoosterBlue) {
    Column(
        modifier
            .clip(GbShapes.Medium)
            .background(accentFill(accent, Tint.FillSubtle))
            .border(Dimens.BorderThin, accentBorder(accent, Tint.BorderSoft), GbShapes.Medium)
            .padding(horizontal = Dimens.StatPaddingH, vertical = Dimens.StatPaddingV),
        verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    }
}

@Composable
@Suppress("FunctionNaming")
fun GbAvatar(label: String, seed: String, modifier: Modifier = Modifier) {
    val color = avatarAccent(seed)
    Box(
        modifier
            .size(Dimens.AvatarSize)
            .clip(GbShapes.Round)
            .background(accentFill(color, Tint.FillStrong))
            .border(Dimens.BorderThin, accentBorder(color, Tint.BorderStrong), GbShapes.Round),
        contentAlignment = Alignment.Center,
    ) {
        Text(label.trim().take(1).uppercase(), color = color, fontWeight = FontWeight.Bold)
    }
}
