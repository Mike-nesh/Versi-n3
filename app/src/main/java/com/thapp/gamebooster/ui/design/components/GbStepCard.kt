package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.CyberCardElevated
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.StatusSuccess
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.theme.Tint
import com.thapp.gamebooster.ui.theme.accentFill

enum class GbStepStatus { DONE, CURRENT, PENDING }

/** Estado de cada paso a partir de «¿está hecho?»: todo lo anterior al último hecho cuenta como hecho. */
fun gbStepStatuses(done: List<Boolean>): List<GbStepStatus> {
    val lastDone = done.indexOfLast { it }
    val current = (lastDone + 1).takeIf { it < done.size }
    return done.indices.map { index ->
        when {
            index <= lastDone -> GbStepStatus.DONE
            index == current -> GbStepStatus.CURRENT
            else -> GbStepStatus.PENDING
        }
    }
}

/** Paso numerado de un asistente. Solo el paso actual nace abierto; se puede plegar y abrir. */
@Composable
@Suppress("FunctionNaming")
fun GbStepCard(
    number: Int,
    title: String,
    subtitle: String,
    status: GbStepStatus,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(status) { mutableStateOf(status == GbStepStatus.CURRENT) }
    val accent = when (status) {
        GbStepStatus.DONE -> StatusSuccess
        GbStepStatus.CURRENT -> AccentBrand
        GbStepStatus.PENDING -> null
    }
    GbPanel(modifier, accent = accent) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.TouchTargetMin)
                .clickable(role = Role.Button) { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMd),
        ) {
            GbStepMarker(number, status)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
                Text(
                    title,
                    color = TextPrimaryDark,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                GbBadge(stringResource(stepStatusLabel(status)), accent ?: TextSecondary)
            }
            GbExpandLabel(expanded)
        }
        if (expanded) {
            Text(subtitle, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun GbStepMarker(number: Int, status: GbStepStatus) {
    val color = when (status) {
        GbStepStatus.DONE -> StatusSuccess
        GbStepStatus.CURRENT -> AccentBrand
        GbStepStatus.PENDING -> TextSecondary
    }
    val fill = if (status == GbStepStatus.PENDING) CyberCardElevated else accentFill(color, Tint.FillMedium, CyberCardElevated)
    Surface(
        modifier = Modifier.size(Dimens.StepMarkerSize),
        shape = GbShapes.Round,
        color = fill,
        border = BorderStroke(Dimens.BorderEmphasis, color),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (status == GbStepStatus.DONE) {
                GlyphIcon(BoosterGlyph.CHECK, Modifier.size(Dimens.IconMd), tint = color)
            } else {
                Text(number.toString(), color = color, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private fun stepStatusLabel(status: GbStepStatus): Int = when (status) {
    GbStepStatus.DONE -> R.string.common_done
    GbStepStatus.CURRENT -> R.string.adb_ui_step_current
    GbStepStatus.PENDING -> R.string.adb_ui_step_pending
}
