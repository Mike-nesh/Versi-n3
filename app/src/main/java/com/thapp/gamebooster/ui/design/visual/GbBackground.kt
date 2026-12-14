@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.design.visual

import com.thapp.gamebooster.ui.theme.solidTint

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.CyberBlack
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.Tint
import com.thapp.gamebooster.ui.design.layout.LocalDeviceProfile
import com.thapp.gamebooster.ui.design.layout.PerformanceTier

@Composable
@Suppress("FunctionNaming")
fun GbBackground(
    modifier: Modifier = Modifier,
    accent: Color = BoosterCyan,
    content: @Composable BoxScope.() -> Unit,
) {
    val glow = LocalDeviceProfile.current.tier != PerformanceTier.LITE
    CompositionLocalProvider(LocalContentColor provides TextPrimaryDark) {
        Box(
            modifier.fillMaxSize().drawWithCache {
                val glowBrush = if (glow) {
                    Brush.radialGradient(
                        listOf(solidTint(CyberBlack, accent, Tint.Glow), CyberBlack),
                        center = Offset(size.width * 0.2f, 0f),
                        radius = size.width * 0.9f,
                    )
                } else {
                    null
                }
                onDrawBehind {
                    drawRect(CyberBlack)
                    if (glowBrush != null) drawRect(glowBrush)
                }
            },
            content = content,
        )
    }
}
