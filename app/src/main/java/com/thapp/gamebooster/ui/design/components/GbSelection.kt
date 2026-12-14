package com.thapp.gamebooster.ui.design.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.theme.AccentBrand
import com.thapp.gamebooster.ui.theme.CyberBlack
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.CyberSurface
import com.thapp.gamebooster.ui.theme.Dimens
import com.thapp.gamebooster.ui.theme.GbShapes
import com.thapp.gamebooster.ui.theme.StatusSuccess
import com.thapp.gamebooster.ui.theme.TextDisabledDark
import com.thapp.gamebooster.ui.theme.TextPrimaryDark
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.theme.Tint
import com.thapp.gamebooster.ui.theme.accentFill

/**
 * Interruptor único. Con `onCheckedChange = null` el interruptor es solo visual
 * (lo usa [GbSwitchRow], cuya fila entera es la que se pulsa).
 */
@Composable
@Suppress("FunctionNaming")
fun GbSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = StatusSuccess,
) {
    val stateLabel = stringResource(if (checked) R.string.switch_state_on else R.string.switch_state_off)
    val semanticsModifier = if (onCheckedChange != null) {
        modifier.semantics { stateDescription = stateLabel }
    } else {
        modifier
    }
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = semanticsModifier,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedTrackColor = activeColor,
            checkedThumbColor = CyberBlack,
            checkedBorderColor = activeColor,
            uncheckedTrackColor = CyberBlack,
            uncheckedThumbColor = TextPrimaryDark,
            uncheckedBorderColor = TextSecondary,
            disabledCheckedTrackColor = CyberCardBorder,
            disabledCheckedThumbColor = TextSecondary,
            disabledUncheckedTrackColor = CyberBlack,
            disabledUncheckedThumbColor = TextDisabledDark,
        ),
    )
}

/** Fila con título, subtítulo opcional e interruptor; toda la fila es el objetivo táctil. */
@Composable
@Suppress("FunctionNaming")
fun GbSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    titleStyle: TextStyle = MaterialTheme.typography.titleSmall,
    subtitleStyle: TextStyle = MaterialTheme.typography.bodySmall,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.TouchTargetMin)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = Dimens.SpaceSm, vertical = Dimens.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMd),
    ) {
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs),
        ) {
            Text(
                title,
                color = if (enabled) TextPrimaryDark else TextDisabledDark,
                style = titleStyle,
            )
            subtitle?.let { Text(it, color = TextSecondary, style = subtitleStyle) }
        }
        GbSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
@Suppress("FunctionNaming")
fun GbChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier.heightIn(min = Dimens.TouchTargetMin),
        enabled = enabled,
        shape = GbShapes.Control,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = CyberSurface,
            labelColor = TextPrimaryDark,
            selectedContainerColor = accentFill(AccentBrand, Tint.FillStrong),
            selectedLabelColor = AccentBrand,
        ),
        border = BorderStroke(Dimens.BorderThin, if (selected) AccentBrand else CyberCardBorder),
    )
}

/** Fila de opciones que salta de línea (chips, insignias). */
@Composable
@OptIn(ExperimentalLayoutApi::class)
@Suppress("FunctionNaming")
fun GbChoiceRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Dimens.ChoiceGap),
        verticalArrangement = Arrangement.spacedBy(Dimens.ChoiceGap),
    ) { content() }
}

/** Opciones excluyentes en chips: una sola elegida; `label` convierte cada opción en su texto. */
@Composable
@Suppress("FunctionNaming")
fun <T> GbFilterChips(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
) {
    GbChoiceRow(modifier) {
        options.forEach { option ->
            GbChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option)) })
        }
    }
}

/** Fila de una opción excluyente (lista de radios); toda la fila es el objetivo táctil. */
@Composable
@Suppress("FunctionNaming")
fun GbRadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.TouchTargetMin)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = Dimens.SpaceSm, vertical = Dimens.SpaceXs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.SpaceMd),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(
                selectedColor = AccentBrand,
                unselectedColor = TextSecondary,
                disabledSelectedColor = TextDisabledDark,
                disabledUnselectedColor = TextDisabledDark,
            ),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.SpaceXs)) {
            Text(
                title,
                color = if (enabled) TextPrimaryDark else TextDisabledDark,
                style = MaterialTheme.typography.titleSmall,
            )
            subtitle?.let { Text(it, color = TextSecondary, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
