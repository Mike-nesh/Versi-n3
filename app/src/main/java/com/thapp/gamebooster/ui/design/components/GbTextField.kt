package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.StatusError
import com.thapp.gamebooster.ui.theme.TextDisabledDark
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary

/** Teclado del campo: texto, números, o código numérico que se oculta al escribir. */
enum class GbKeyboard { Text, Number, Secret }

@Composable
@Suppress("FunctionNaming", "LongParameterList")
fun GbTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    isError: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboard: GbKeyboard = GbKeyboard.Text,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(label) },
        supportingText = supportingText?.let { { Text(it) } },
        isError = isError,
        singleLine = singleLine,
        shape = GbShapes.Control,
        visualTransformation = if (keyboard == GbKeyboard.Secret) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = when (keyboard) {
                GbKeyboard.Text -> KeyboardType.Text
                GbKeyboard.Number -> KeyboardType.Number
                GbKeyboard.Secret -> KeyboardType.NumberPassword
            },
        ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TextPrimaryDark,
            unfocusedTextColor = TextPrimaryDark,
            disabledTextColor = TextDisabledDark,
            focusedBorderColor = AccentBrand,
            unfocusedBorderColor = CyberCardBorder,
            errorBorderColor = StatusError,
            cursorColor = AccentBrand,
            focusedLabelColor = AccentBrand,
            unfocusedLabelColor = TextSecondary,
            errorLabelColor = StatusError,
            focusedSupportingTextColor = TextSecondary,
            unfocusedSupportingTextColor = TextSecondary,
            errorSupportingTextColor = StatusError,
        ),
    )
}
