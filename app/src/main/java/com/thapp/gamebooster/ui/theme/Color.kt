@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.theme

import androidx.compose.ui.graphics.Color

/*
 * Tokens de color. ÚNICO sitio con valores hex y ÚNICO sitio donde se mezclan tintes.
 * Orden: 1 paleta · 2 superficies y texto · 3 esquema Material · 4 estado · 5 modo y acento · 6 marcas OEM · 7 tintes.
 * Las pantallas piden el ROL (StatusWarning, AccentCatalog), no el color de la paleta.
 */

// ── 1. Paleta base ──────────────────────────────────────────────────────────────────────────
val BoosterGreen = Color(0xFF42D2A0)
val BoosterAmber = Color(0xFFF4B860)
val BoosterRed = Color(0xFFFF8F8F)
val BoosterBlue = Color(0xFF8DBBFF)
val BoosterCyan = Color(0xFF62C8E8)
val BoosterPurple = Color(0xFFBCA8F5)
val BoosterGold = Color(0xFFF0C76B)

// ── 2. Superficies y texto ──────────────────────────────────────────────────────────────────
val CyberBlack = Color(0xFF0B1118)
val CyberSurface = Color(0xFF111A24)
val CyberCardBg = Color(0xFF172330)
val CyberCardElevated = Color(0xFF202F3E)
val CyberCardBorder = Color(0xFF304253)

val TextPrimaryDark = Color(0xFFF1F5F9)
val TextSecondaryDark = Color(0xFF9AAABB)
val TextSecondary = TextSecondaryDark
val TextDisabledDark = Color(0xFF68798A)

val CyberBackgroundDark = CyberBlack
val CyberSurfaceDark = CyberSurface
val CyberSurfaceVariantDark = CyberCardElevated
val CyberPrimaryCyan = BoosterCyan
val CyberSecondaryPurple = BoosterPurple
val CyberTertiaryEmerald = BoosterGreen

// ── 3. Esquema Material oscuro (antes literales en Theme.kt) ────────────────────────────────
val OnPrimaryDark = Color(0xFF10232A)
val PrimaryContainerDark = Color(0xFF203743)
val OnPrimaryContainerDark = Color(0xFFD9F0F6)
val OnSecondaryDark = Color(0xFF211C30)
val SecondaryContainerDark = Color(0xFF332C45)
val OnSecondaryContainerDark = Color(0xFFECE6F8)
val OnTertiaryDark = Color(0xFF11251F)
val ErrorDark = Color(0xFFFF8585)
val OnErrorDark = Color(0xFF370007)

// ── 4. Roles de estado ──────────────────────────────────────────────────────────────────────
val StatusSuccess = BoosterGreen
val StatusWarning = BoosterAmber
val StatusError = BoosterRed
val StatusInfo = BoosterBlue

// ── 5. Modo de acceso y acento por familia de función ───────────────────────────────────────
val ModeNormalGreen = BoosterGreen
val ModeAdbBlue = BoosterBlue
val ModeRootRed = BoosterRed

val AccentBrand = BoosterCyan
val AccentVip = BoosterGold
val AccentAdb = BoosterCyan
val AccentMonitoring = BoosterPurple
val AccentCatalog = BoosterGold
val AccentDiagnostics = BoosterBlue
val AccentPermissions = BoosterAmber

// ── 6. Marcas de fabricante (acento de la guía de segundo plano) ────────────────────────────
val OemSamsung = Color(0xFF5B8DEF)
val OemXiaomi = Color(0xFFFF7A29)
val OemOppo = Color(0xFF2FD07F)
val OemRedMagic = Color(0xFFFF2D4D)
val OemAlcatel = Color(0xFFFF4D6D)
val OemHuawei = Color(0xFFFF5A5A)
val OemVivo = Color(0xFF4DA3FF)
val OemMotorola = Color(0xFF5C92FA)
val OemGoogle = Color(0xFF82B1FF)

// ── 7. Tintes: mezcla de una superficie con un acento ───────────────────────────────────────
/** Fracciones de mezcla (0..1) hacia el acento. Pedir siempre por rol, no por número. */
object Tint {
    const val Glow = 0.07f

    const val FillSubtle = 0.12f
    const val FillMedium = 0.16f
    const val FillStrong = 0.20f

    const val BorderSoft = 0.30f
    const val BorderMedium = 0.40f
    const val BorderStrong = 0.50f
    const val BorderAccent = 0.60f

    const val ShieldPulse = 0.35f
    const val ShieldGlowActive = 0.30f
    const val ShieldGlowIdle = 0.10f
    const val ShieldRingActive = 0.90f
    const val ShieldRingIdle = 0.45f
    const val ShieldFillActive = 0.22f
    const val ShieldFillIdle = 0.08f
}

fun solidTint(base: Color, accent: Color, ratio: Float): Color {
    val t = ratio.coerceIn(0f, 1f)
    return Color(
        red = base.red + (accent.red - base.red) * t,
        green = base.green + (accent.green - base.green) * t,
        blue = base.blue + (accent.blue - base.blue) * t,
        alpha = 1f,
    )
}

/** Relleno tintado sobre una superficie (por defecto, la de panel). */
fun accentFill(accent: Color, level: Float = Tint.FillMedium, base: Color = CyberCardBg): Color =
    solidTint(base, accent, level)

/** Borde tintado sobre el borde de panel (por defecto). */
fun accentBorder(accent: Color, level: Float = Tint.BorderMedium, base: Color = CyberCardBorder): Color =
    solidTint(base, accent, level)

private const val AVATAR_SATURATION = 0.55f
private const val AVATAR_VALUE = 0.95f
private val AVATAR_HUES = floatArrayOf(205f, 265f, 160f, 25f, 330f, 45f)

/** Color estable por texto (inicial de juego sin icono). */
fun avatarAccent(seed: String): Color =
    Color.hsv(AVATAR_HUES[(seed.hashCode() and Int.MAX_VALUE) % AVATAR_HUES.size], AVATAR_SATURATION, AVATAR_VALUE)
