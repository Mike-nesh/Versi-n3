@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.design.layout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

private const val MIN_FONT_SCALE = 0.85f
private const val MAX_FONT_SCALE = 1.50f

@Composable
@Suppress("FunctionNaming")
fun isCompactWidth(): Boolean {
    val density = LocalDensity.current
    return with(density) { LocalWindowInfo.current.containerSize.width.toDp() < Dimens.BreakpointCompact }
}

@Composable
@Suppress("FunctionNaming")
fun GbFeed(
    modifier: Modifier = Modifier,
    minCardWidth: Dp = Dimens.FeedCardMinWidth,
    singleColumn: Boolean = false,
    content: LazyGridScope.() -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val compact = maxWidth < Dimens.BreakpointCompact
        val gutter = when {
            compact -> Dimens.ScreenGutterCompact
            maxWidth < Dimens.BreakpointWideGutter -> Dimens.ScreenGutter
            else -> Dimens.ScreenGutterWide
        }
        val useSingle = singleColumn || maxWidth < Dimens.BreakpointSingleColumn
        val gap = if (compact) Dimens.FeedGapCompact else Dimens.FeedGap
        val maxContentWidth = if (useSingle) Dimens.ContentMaxWidthSingle else Dimens.ContentMaxWidthWide
        LazyVerticalGrid(
            columns = if (useSingle) GridCells.Fixed(1) else GridCells.Adaptive(minCardWidth * fontScale),
            modifier = Modifier.widthIn(max = maxContentWidth).fillMaxSize(),
            contentPadding = PaddingValues(
                start = gutter,
                end = gutter,
                top = Dimens.ScreenPaddingTop,
                bottom = Dimens.ScreenPaddingBottom,
            ),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            content = content,
        )
    }
}

fun LazyGridScope.fullItem(key: String, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
@Suppress("FunctionNaming")
fun ScreenHeading(eyebrow: String, title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.HeadingGap)) {
        Text(eyebrow.uppercase(), color = BoosterCyan, style = MaterialTheme.typography.labelMedium)
        Text(
            title,
            color = TextPrimaryDark,
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(subtitle, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
@Suppress("FunctionNaming")
fun AdaptivePair(first: @Composable () -> Unit, second: @Composable () -> Unit) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= Dimens.BreakpointPair * fontScale) {
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.PairGap)) {
                Box(Modifier.weight(1f)) { first() }
                Box(Modifier.weight(1f)) { second() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm)) {
                first()
                second()
            }
        }
    }
}
