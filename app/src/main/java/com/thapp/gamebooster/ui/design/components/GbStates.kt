package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.StatusError
import com.thapp.gamebooster.ui.theme.StatusWarning
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

/** Cuerpo común de los estados: título, mensaje y una acción opcional, centrados en un panel. */
@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun GbStateBody(
    tone: Color?,
    title: String?,
    message: String?,
    modifier: Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionKind: GbButtonKind = GbButtonKind.Secondary,
) {
    GbPanel(modifier.semantics { liveRegion = LiveRegionMode.Polite }, accent = tone) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        ) {
            title?.let {
                Text(
                    it,
                    color = TextPrimaryDark,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
            }
            message?.let {
                Text(
                    it,
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (actionLabel != null && onAction != null) GbButton(actionLabel, onAction, kind = actionKind)
    }
}

/** Cargando. El mensaje es opcional: sin él solo gira el indicador. */
@Composable
@Suppress("FunctionNaming")
fun GbLoading(modifier: Modifier = Modifier, message: String? = null) {
    GbPanel(modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceSm),
        ) {
            CircularProgressIndicator(
                Modifier.size(Dimens.IconXl),
                color = AccentBrand,
                strokeWidth = Dimens.BorderEmphasis,
            )
            message?.let {
                Text(it, color = TextSecondary, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
fun GbEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) = GbStateBody(null, title, message, modifier, actionLabel, onAction)

/** Error recuperable: siempre ofrece reintentar (texto común por defecto). */
@Composable
@Suppress("FunctionNaming", "LongParameterList")
fun GbErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    retryLabel: String = stringResource(R.string.common_retry),
) = GbStateBody(StatusError, title, message, modifier, retryLabel, onRetry)

/** Falta un permiso: la acción lleva a quien lo concede. */
@Composable
@Suppress("FunctionNaming", "LongParameterList")
fun GbNoPermissionState(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
) = GbStateBody(StatusWarning, title, message, modifier, actionLabel, onAction, GbButtonKind.Primary)

/** Esta función no existe en este dispositivo: explica por qué, sin acción. */
@Composable
@Suppress("FunctionNaming")
fun GbUnsupportedState(message: String, modifier: Modifier = Modifier, title: String? = null) =
    GbStateBody(null, title, message, modifier)
