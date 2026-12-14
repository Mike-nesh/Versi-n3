package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.TextDisabledDark
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import kotlin.math.roundToInt

/**
 * Valor numérico con deslizador por pasos (base de `FunctionValueDialog`). `valueText` es el valor
 * ya formateado con su unidad; el lector de pantalla lo anuncia en lugar del número crudo.
 */
@Composable
@Suppress("FunctionNaming", "LongParameterList")
fun GbNumberControl(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    step: Float = 1f,
    valueText: String = value.roundToInt().toString(),
    enabled: Boolean = true,
) {
    val steps = ((range.endInclusive - range.start) / step).roundToInt().minus(1).coerceAtLeast(0)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                label,
                color = if (enabled) TextPrimaryDark else TextDisabledDark,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                valueText,
                color = if (enabled) AccentBrand else TextDisabledDark,
                style = MaterialTheme.typography.titleSmall,
            )
        }
        Slider(
            value = value.coerceIn(range),
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().semantics { stateDescription = valueText },
            enabled = enabled,
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(
                thumbColor = AccentBrand,
                activeTrackColor = AccentBrand,
                inactiveTrackColor = CyberCardBorder,
            ),
        )
    }
}
