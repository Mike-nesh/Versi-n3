package com.thapp.gamebooster.ui.adb

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.TextSecondary
import com.thapp.gamebooster.ui.design.components.GbExpandLabel

@Composable
@Suppress("FunctionNaming")
fun DaemonToolsPanel(viewModel: DaemonToolsViewModel = hiltViewModel()) {
    val results by viewModel.results.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var openTool by rememberSaveable { mutableStateOf<String?>(null) }

    GbPanel {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                GbBadge(stringResource(R.string.daemon_tools_badge), BoosterCyan)
                GbSectionHeader(stringResource(R.string.daemon_tools_title))
            }
            GbExpandLabel(expanded)
        }
        if (expanded) {
            Text(
                stringResource(R.string.daemon_tools_subtitle),
                color = TextSecondary,
                style = MaterialTheme.typography.bodyMedium,
            )
            daemonTools.forEach { tool ->
                DaemonToolRow(
                    tool = tool,
                    open = openTool == tool.id,
                    sending = busy == tool.id,
                    enabled = busy == null,
                    result = results[tool.id],
                    onToggle = { openTool = if (openTool == tool.id) null else tool.id },
                    onSend = viewModel::send,
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun DaemonToolRow(
    tool: DaemonTool,
    open: Boolean,
    sending: Boolean,
    enabled: Boolean,
    result: String?,
    onToggle: () -> Unit,
    onSend: (DaemonTool, Map<String, String>) -> Unit,
) {
    val values = remember(tool.id) {
        mutableStateMapOf<String, String>().apply { tool.fields.forEach { put(it.key, it.default) } }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(tool.title),
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
        )
        GbExpandLabel(open)
    }
    if (open) {
        tool.fields.forEach { field ->
            OutlinedTextField(
                value = values[field.key].orEmpty(),
                onValueChange = { values[field.key] = it },
                label = { Text(field.key) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        GbButton(
            stringResource(if (sending) R.string.daemon_tools_sending else R.string.daemon_tools_send),
            { onSend(tool, values.toMap()) },
            enabled = enabled,
            kind = GbButtonKind.Secondary,
        )
    }
    result?.let { GbNotice(it) }
}
