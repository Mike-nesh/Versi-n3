package com.thapp.gamebooster.ui.boost.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import com.thapp.gamebooster.ui.design.components.GbChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.boost.catalog.CatalogActionItem
import com.thapp.gamebooster.ui.boost.catalog.CatalogOption
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.theme.TextSecondary
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

@Composable
@Suppress("FunctionNaming")
fun FunctionValueDialog(
    item: CatalogActionItem,
    options: List<CatalogOption>,
    onDismiss: () -> Unit,
    onSubmit: (String?) -> Unit,
) {
    var selectedOption by rememberSaveable(item.number) {
        mutableStateOf(options.firstOrNull()?.value.orEmpty())
    }
    var corner by rememberSaveable(item.number) { mutableStateOf("TOP_START") }
    var packageText by rememberSaveable(item.number) { mutableStateOf("") }
    val needsPackage = item.descriptor.inputKind in setOf("package", "mute_package")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (item.descriptor.inputKind == "overlay") {
                GbChoiceRow {
                    listOf("TOP_START" to "↖", "TOP_END" to "↗", "BOTTOM_START" to "↙", "BOTTOM_END" to "↘")
                        .forEach { (value, arrow) ->
                            GbChip(
                                selected = corner == value,
                                onClick = { corner = value },
                                label = { Text(arrow) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                }
            }
            FunctionValueDialogBody(
                mechanism = item.mechanism,
                options = options,
                selectedOption = selectedOption,
                onSelectOption = { selectedOption = it },
                needsPackage = needsPackage,
                packageText = packageText,
                onPackageChange = { packageText = it.trim() },
            )
            }
        },
        confirmButton = {
            Button(
                onClick = { val value = if (item.descriptor.inputKind == "overlay") {
                        "$corner|14|green"
                    } else {
                        resolveSubmittedValue(item.descriptor.inputKind, selectedOption, packageText)
                    }
                    onSubmit(value) },
                enabled = !needsPackage || packageText.contains("."),
            ) {
                Text(stringResource(R.string.ui_action_apply_4ac3b3))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun FunctionValueDialogBody(
    mechanism: String,
    options: List<CatalogOption>,
    selectedOption: String,
    onSelectOption: (String) -> Unit,
    needsPackage: Boolean,
    packageText: String,
    onPackageChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(mechanism, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        if (options.isNotEmpty()) {
            GbChoiceRow {
                options.forEach { option ->
                    GbChip(
                        selected = selectedOption == option.value,
                        onClick = { onSelectOption(option.value) },
                        label = { Text(option.label) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
        if (needsPackage) {
            OutlinedTextField(
                value = packageText,
                onValueChange = onPackageChange,
                label = { Text(stringResource(R.string.ui_package_name)) },
                placeholder = { Text(stringResource(R.string.ui_app_package_example)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun resolveSubmittedValue(inputKind: String?, selectedOption: String, packageText: String): String? =
    when (inputKind) {
        "package" -> "${selectedOption.ifBlank { "add" }}:$packageText"
        "mute_package" -> "${selectedOption.ifBlank { "15" }}:$packageText"
        else -> selectedOption.ifBlank { null }
    }
