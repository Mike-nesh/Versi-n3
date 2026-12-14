package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.CyberBlack
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.ModeAdbBlue
import com.thapp.gamebooster.ui.theme.ModeNormalGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.StatusError
import com.thapp.gamebooster.ui.theme.StatusSuccess
import com.thapp.gamebooster.ui.theme.StatusWarning
import com.thapp.gamebooster.ui.theme.TextDisabledDark
import com.thapp.gamebooster.ui.theme.Tint
import com.thapp.gamebooster.ui.theme.accentBorder
import com.thapp.gamebooster.ui.theme.accentFill

/** Etiqueta corta con tinte. Una sola función: el color es un parámetro con valor por defecto. */
@Composable
@Suppress("FunctionNaming")
fun GbBadge(label: String, color: Color = AccentBrand, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = accentFill(color, Tint.FillMedium),
        border = BorderStroke(Dimens.BorderThin, accentBorder(color, Tint.BorderStrong)),
        shape = GbShapes.Small,
    ) {
        Text(
            label,
            Modifier.padding(horizontal = Dimens.TagPaddingH, vertical = Dimens.TagPaddingV),
            color = color,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** Modos de acceso a mostrar; cada ventana traduce su tipo de dominio a este. */
enum class GbAccessMode { Normal, Adb, Root }

/** Insignia del modo de acceso: la única forma de mostrarlo. */
@Composable
@Suppress("FunctionNaming")
fun ModeBadge(mode: GbAccessMode, modifier: Modifier = Modifier) {
    val (label, color) = when (mode) {
        GbAccessMode.Root -> R.string.diagnostic_root to ModeRootRed
        GbAccessMode.Adb -> R.string.shell_mode_adb to ModeAdbBlue
        GbAccessMode.Normal -> R.string.diagnostic_normal to ModeNormalGreen
    }
    GbBadge(stringResource(label), color, modifier)
}

/** Píldora rellena con el estado de soporte de una función en este dispositivo. */
@Composable
@Suppress("FunctionNaming")
fun GbStatusPill(support: FeatureSupport, modifier: Modifier = Modifier) {
    val (label, color) = when (support) {
        FeatureSupport.SUPPORTED -> R.string.diagnostic_supported to StatusSuccess
        FeatureSupport.REQUIRES_SHELL -> R.string.diagnostic_requires_shell to StatusWarning
        FeatureSupport.REQUIRES_ROOT -> R.string.diagnostic_requires_root to StatusError
        FeatureSupport.OEM_ONLY -> R.string.diagnostic_oem_only to StatusWarning
        FeatureSupport.NOT_SUPPORTED -> R.string.diagnostic_unsupported to StatusError
        FeatureSupport.UNVERIFIED -> R.string.diagnostic_unverified to TextDisabledDark
    }
    Text(
        text = stringResource(label),
        style = MaterialTheme.typography.labelLarge,
        color = CyberBlack,
        modifier = modifier
            .background(color = color, shape = GbShapes.Tag)
            .padding(horizontal = Dimens.TagPaddingH, vertical = Dimens.TagPaddingV),
    )
}
