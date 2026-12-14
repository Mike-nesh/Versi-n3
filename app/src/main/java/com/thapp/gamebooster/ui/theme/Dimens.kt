@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.theme

import androidx.compose.ui.unit.dp

/**
 * Tokens de medida. ÚNICO archivo (junto con Color, Type, Shapes y Motion) donde se escriben
 * números crudos; el resto de `ui/` usa estos nombres.
 * Se usa la escala `Space*` solo para definir roles; las pantallas piden el ROL (`PanelPadding`, `RowHeight`).
 */
object Dimens {
    // ── Escala base de espaciado ────────────────────────────────────────────────────────────
    val Space2xs = 2.dp
    val SpaceXs = 4.dp
    val SpaceSm = 8.dp
    val SpaceMd = 12.dp
    val SpaceLg = 16.dp
    val SpaceXl = 20.dp
    val Space2xl = 24.dp
    val Space3xl = 32.dp
    val Space4xl = 48.dp

    // ── Radios ──────────────────────────────────────────────────────────────────────────────
    val RadiusTag = 6.dp
    val RadiusSm = 10.dp
    val RadiusControl = 12.dp
    val RadiusMd = 16.dp
    val RadiusPanel = 20.dp
    val RadiusLg = 22.dp

    // ── Bordes y elevaciones ────────────────────────────────────────────────────────────────
    val BorderThin = 1.dp
    val BorderEmphasis = 2.dp
    val ElevationFlat = 0.dp
    val ElevationRaised = 2.dp
    val ElevationOverlay = 6.dp

    // ── Iconos y gráficos ───────────────────────────────────────────────────────────────────
    val IconSm = 16.dp
    val IconMd = 20.dp
    val IconLg = 24.dp
    val IconXl = 32.dp
    val AvatarSize = 40.dp
    val HeroGraphicSize = 176.dp

    // ── Controles y filas ───────────────────────────────────────────────────────────────────
    val TouchTargetMin = 48.dp
    val ControlHeight = 48.dp
    val ControlHeightCompact = 40.dp
    val RowHeight = 56.dp
    val RowHeightCompact = 44.dp
    val TagPaddingH = 10.dp
    val TagPaddingV = 4.dp

    // ── Métricas y gestos ───────────────────────────────────────────────────────────────────
    val MetricTileMinWidth = 150.dp
    val MetricGap = SpaceSm
    val StepMarkerSize = 36.dp
    const val MetricFontScaleMax = 1.45f
    const val ChevronExpandedDegrees = 90f

    // ── Paneles (tarjetas) ──────────────────────────────────────────────────────────────────
    val PanelPadding = 16.dp
    val PanelPaddingCompact = 12.dp
    val PanelSpacing = 12.dp
    val StatPaddingH = 12.dp
    val StatPaddingV = 8.dp

    // ── Pantalla y listado (GbFeed) ─────────────────────────────────────────────────────────
    val ScreenGutter = 20.dp
    val ScreenGutterCompact = 12.dp
    val ScreenGutterWide = 28.dp
    val ScreenPaddingTop = 16.dp
    val ScreenPaddingBottom = 28.dp
    val FeedGap = 16.dp
    val FeedGapCompact = 10.dp
    val HeadingGap = 8.dp
    val SectionHeadingGap = 6.dp
    val ChoiceGap = 8.dp
    val PairGap = 12.dp

    // ── Puntos de corte y anchos máximos ────────────────────────────────────────────────────
    val BreakpointCompact = 360.dp
    val BreakpointSingleColumn = 580.dp
    val BreakpointWideGutter = 720.dp
    val BreakpointPair = 420.dp
    val FeedCardMinWidth = 320.dp
    val FeedCardMinWidthWide = 340.dp
    val ContentMaxWidthSingle = 840.dp
    val ContentMaxWidthWide = 1280.dp
    val DialogMaxWidth = 560.dp
    val PaneSideWidth = 280.dp

    // ── Nombres antiguos (alias). Cada fase de ventana migra sus usos al rol nuevo y la
    //    Fase 10 borra estos alias. No añadir nada aquí. ──────────────────────────────────────
    val SpacingXSmall = SpaceXs
    val SpacingSmall = SpaceSm
    val SpacingMedium = SpaceMd
    val SpacingLarge = SpaceLg
    val SpacingXLarge = Space2xl
    val ScreenHorizontalPadding = ScreenGutter
    val CardCornerRadius = RadiusPanel
    val CardBorderWidth = BorderThin
    val CardInnerPadding = PanelPadding
    val CardSpacing = PanelSpacing
    val ButtonHeight = ControlHeight
}
