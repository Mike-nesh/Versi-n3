package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.StatusError
import com.thapp.gamebooster.ui.theme.StatusSuccess
import com.thapp.gamebooster.ui.theme.StatusWarning
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.Tint
import com.thapp.gamebooster.ui.theme.accentBorder
import com.thapp.gamebooster.ui.theme.accentFill

enum class GbNoticeKind(internal val tone: Color) {
    Info(AccentBrand),
    Success(StatusSuccess),
    Warning(StatusWarning),
    Error(StatusError),
}

/**
 * Mensaje en línea. `accent` es transitorio: solo para los avisos con un color propio (VIP dorado)
 * hasta que su ventana se rehaga; el código nuevo usa `kind`.
 */
@Composable
@Suppress("FunctionNaming")
fun GbNotice(
    text: String,
    modifier: Modifier = Modifier,
    kind: GbNoticeKind = GbNoticeKind.Info,
    accent: Color? = null,
) {
    val tone = accent ?: kind.tone
    Surface(
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = accentFill(tone, Tint.FillMedium),
        border = BorderStroke(Dimens.BorderThin, accentBorder(tone, Tint.BorderMedium)),
        shape = GbShapes.Panel,
    ) {
        Text(
            text,
            Modifier.padding(Dimens.PanelPadding),
            color = TextPrimaryDark,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
