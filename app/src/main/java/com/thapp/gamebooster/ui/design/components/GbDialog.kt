package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.CyberCardBg
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.StatusError
import com.thapp.gamebooster.ui.theme.TextDisabledDark
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

/** Tipo de ventana emergente: cambia los botones y el color de la acción. */
enum class GbDialogKind {
    /** Solo informa: un botón que cierra. */
    Info,

    /** Pide confirmar o cancelar. */
    Confirm,

    /** Confirmar borra o no se puede deshacer: la acción va en rojo. */
    Destructive,
}

/**
 * Única ventana emergente de la app. Con `message` y/o `content` (campos, listas) cubre
 * informativa, confirmación, destructiva y con campos.
 * `Info` muestra solo `confirmLabel`; `onConfirm` por defecto cierra.
 */
@Composable
@Suppress("FunctionNaming", "LongParameterList")
fun GbDialog(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
    kind: GbDialogKind = GbDialogKind.Confirm,
    confirmLabel: String? = null,
    onConfirm: (() -> Unit)? = null,
    dismissLabel: String? = null,
    confirmEnabled: Boolean = true,
    dismissEnabled: Boolean = true,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val confirmTint = if (kind == GbDialogKind.Destructive) StatusError else AccentBrand
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier,
        shape = GbShapes.Panel,
        containerColor = CyberCardBg,
        titleContentColor = TextPrimaryDark,
        textContentColor = TextSecondary,
        title = {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        },
        text = if (message != null || content != null) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(Dimens.PanelSpacing)) {
                    message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    content?.invoke(this)
                }
            }
        } else {
            null
        },
        confirmButton = {
            if (confirmLabel != null) {
                TextButton(
                    onClick = onConfirm ?: onDismiss,
                    enabled = confirmEnabled,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = confirmTint,
                        disabledContentColor = TextDisabledDark,
                    ),
                ) { Text(confirmLabel, style = MaterialTheme.typography.labelLarge) }
            }
        },
        dismissButton = if (kind != GbDialogKind.Info && dismissLabel != null) {
            {
                TextButton(
                    onClick = onDismiss,
                    enabled = dismissEnabled,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = TextSecondary,
                        disabledContentColor = TextDisabledDark,
                    ),
                ) { Text(dismissLabel, style = MaterialTheme.typography.labelLarge) }
            }
        } else {
            null
        },
    )
}
