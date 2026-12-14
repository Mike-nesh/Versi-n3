package com.thapp.gamebooster.ui.design.layout

import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity

enum class GbWindow {
    Compact,
    Medium,
    Expanded,
}

@Immutable
data class ShellLayout(
    val window: GbWindow,
    val useRail: Boolean,
    val twoPane: Boolean,
)

private const val TWO_PANE_MAX_FONT_SCALE = 1.3f

val LocalGbWindow = staticCompositionLocalOf { GbWindow.Compact }

@Composable
fun rememberShellLayout(widthClass: WindowWidthSizeClass): ShellLayout {
    val fontScale = LocalDensity.current.fontScale
    val window = when (widthClass) {
        WindowWidthSizeClass.Compact -> GbWindow.Compact
        WindowWidthSizeClass.Medium -> GbWindow.Medium
        else -> GbWindow.Expanded
    }
    return ShellLayout(
        window = window,
        useRail = window != GbWindow.Compact,
        twoPane = window == GbWindow.Expanded && fontScale < TWO_PANE_MAX_FONT_SCALE,
    )
}
