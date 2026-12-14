package com.thapp.gamebooster.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

private const val MIN_EFFECTIVE_FONT_SCALE = 0.85f
private const val MAX_EFFECTIVE_FONT_SCALE = 1.50f
private const val PERCENT_DIVISOR = 100f
private const val DEFAULT_SCALE_PERCENT = 100

val LocalReduceAnimations = staticCompositionLocalOf { false }

/**
 * Roles semánticos que cambiarían con un tema claro o dinámico. Hoy solo existe el oscuro
 * (decisión de la Fase 1, sección 8 del PROGRESO). Código no-composable (enums, mapas) usa los `val` de Color.kt.
 */
@Immutable
class GbColors(
    val success: Color,
    val warning: Color,
    val error: Color,
    val info: Color,
    val modeNormal: Color,
    val modeAdb: Color,
    val modeRoot: Color,
) {
    companion object {
        val Dark = GbColors(
            success = StatusSuccess,
            warning = StatusWarning,
            error = StatusError,
            info = StatusInfo,
            modeNormal = ModeNormalGreen,
            modeAdb = ModeAdbBlue,
            modeRoot = ModeRootRed,
        )
    }
}

val LocalGbColors = staticCompositionLocalOf { GbColors.Dark }

/** Punto único de acceso: `GbTheme.colors`, `.dimens`, `.shapes`, `.motion`; tipografía y esquema por `MaterialTheme`. */
object GbTheme {
    val colors: GbColors
        @Composable @ReadOnlyComposable get() = LocalGbColors.current
    val dimens: Dimens get() = Dimens
    val shapes: GbShapes get() = GbShapes
    val motion: Motion get() = Motion
}

internal val GamerDarkColorScheme = darkColorScheme(
    primary = CyberPrimaryCyan,
    onPrimary = OnPrimaryDark,
    primaryContainer = PrimaryContainerDark,
    onPrimaryContainer = OnPrimaryContainerDark,
    secondary = CyberSecondaryPurple,
    onSecondary = OnSecondaryDark,
    secondaryContainer = SecondaryContainerDark,
    onSecondaryContainer = OnSecondaryContainerDark,
    tertiary = CyberTertiaryEmerald,
    onTertiary = OnTertiaryDark,
    background = CyberBackgroundDark,
    onBackground = TextPrimaryDark,
    surface = CyberSurfaceDark,
    onSurface = TextPrimaryDark,
    surfaceVariant = CyberSurfaceVariantDark,
    onSurfaceVariant = TextSecondary,
    outline = CyberCardBorder,
    surfaceContainer = CyberCardBg,
    surfaceContainerHigh = CyberCardElevated,
    error = ErrorDark,
    onError = OnErrorDark,
)

@Composable
@Suppress("FunctionNaming")
fun GameBoosterTheme(
    @Suppress("UNUSED_PARAMETER") darkTheme: Boolean = true,
    fontScalePercent: Int = DEFAULT_SCALE_PERCENT,
    reduceAnimations: Boolean = false,
    content: @Composable () -> Unit,
) {
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(
        density = baseDensity.density,
        fontScale = (baseDensity.fontScale * (fontScalePercent / PERCENT_DIVISOR))
            .coerceIn(MIN_EFFECTIVE_FONT_SCALE, MAX_EFFECTIVE_FONT_SCALE),
    )

    CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalReduceAnimations provides reduceAnimations,
        LocalGbColors provides GbColors.Dark,
    ) {
        MaterialTheme(
            colorScheme = GamerDarkColorScheme,
            typography = GameBoosterTypography,
            shapes = GameBoosterShapes,
            content = content,
        )
    }
}
