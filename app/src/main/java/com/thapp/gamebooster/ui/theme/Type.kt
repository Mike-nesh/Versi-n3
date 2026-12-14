@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

private fun type(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
)

/** Espaciado entre letras con nombre (único sitio con `.sp` suelto). */
object TypeSpacing {
    val Eyebrow: TextUnit = 2.sp
}

/**
 * Escala completa (los 15 roles de Material 3). Roles y uso real hoy:
 * display* → contadores · headlineLarge/Medium → título de ventana (`ScreenHeading`) ·
 * titleLarge → título de sección · titleMedium/Small → filas y tarjetas ·
 * bodyLarge/Medium/Small → texto corrido (Small = el más usado) · label* → insignias, chips y botones.
 */
val GameBoosterTypography = Typography(
    displayLarge = type(57, 64),
    displayMedium = type(45, 52),
    displaySmall = type(36, 44),
    headlineLarge = type(28, 34, FontWeight.Bold),
    headlineMedium = type(24, 30, FontWeight.Bold),
    headlineSmall = type(22, 28, FontWeight.Bold),
    titleLarge = type(18, 26, FontWeight.Bold),
    titleMedium = type(16, 24, FontWeight.SemiBold),
    titleSmall = type(14, 20, FontWeight.SemiBold),
    bodyLarge = type(16, 24),
    bodyMedium = type(14, 20),
    bodySmall = type(13, 18),
    labelLarge = type(14, 20, FontWeight.SemiBold),
    labelMedium = type(12, 16, FontWeight.Bold),
    labelSmall = type(12, 16, FontWeight.Medium),
)
