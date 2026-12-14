package com.thapp.gamebooster.ui.adb

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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

private enum class DaemonAction(
    @param:StringRes val title: Int,
    @param:StringRes val body: Int,
    @param:StringRes val confirm: Int,
) {
    ROOT(
        R.string.adb_daemon_dialog_root_title,
        R.string.adb_daemon_dialog_root_body,
        R.string.adb_daemon_confirm_start,
    ),
    ADB(
        R.string.adb_daemon_dialog_adb_title,
        R.string.adb_daemon_dialog_adb_body,
        R.string.adb_daemon_confirm_start,
    ),
    STOP(
        R.string.adb_daemon_dialog_stop_title,
        R.string.adb_daemon_dialog_stop_body,
        R.string.adb_daemon_confirm_stop,
    ),
}

@Composable
@Suppress("FunctionNaming")
fun MasterDaemonPanel(
    viewModel: MasterDaemonDiagnosticsViewModel = hiltViewModel(),
) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DaemonAction?>(null) }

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
                GbBadge(stringResource(R.string.adb_daemon_badge), BoosterCyan)
                GbSectionHeader(stringResource(R.string.adb_daemon_title))
            }
            GbExpandLabel(expanded)
        }
        if (expanded) {
            MasterDaemonBody(
                status = status,
                working = working,
                viewModel = viewModel,
                onSelectAction = { pending = it },
            )
        }
    }

    pending?.let { action ->
        DaemonActionDialog(
            action = action,
            onDismiss = { pending = null },
            onConfirm = {
                pending = null
                when (action) {
                    DaemonAction.ROOT -> viewModel.installAndStartConfirmed()
                    DaemonAction.ADB -> viewModel.installAndStartAdbConfirmed()
                    DaemonAction.STOP -> viewModel.shutdownConfirmed()
                }
            },
        )
    }
}

@Composable
@Suppress("FunctionNaming")
private fun MasterDaemonBody(
    status: String,
    working: Boolean,
    viewModel: MasterDaemonDiagnosticsViewModel,
    onSelectAction: (DaemonAction) -> Unit,
) {
    Text(
        stringResource(R.string.adb_daemon_subtitle),
        color = TextSecondary,
        style = MaterialTheme.typography.bodyMedium,
    )
    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
    GbNotice(status)
    GbButton(
        stringResource(R.string.adb_daemon_btn_inspect),
        viewModel::inspectMasterDaemon,
        enabled = !working,
        kind = GbButtonKind.Secondary,
    )
    GbButton(
        stringResource(R.string.adb_daemon_btn_gbmd),
        viewModel::inspectGbmd,
        enabled = !working,
        kind = GbButtonKind.Secondary,
    )
    GbButton(
        stringResource(R.string.adb_daemon_btn_root),
        { onSelectAction(DaemonAction.ROOT) },
        enabled = !working,
    )
    GbButton(
        stringResource(R.string.adb_daemon_btn_adb),
        { onSelectAction(DaemonAction.ADB) },
        enabled = !working,
        kind = GbButtonKind.Secondary,
    )
    GbButton(
        stringResource(R.string.adb_daemon_btn_stop),
        { onSelectAction(DaemonAction.STOP) },
        enabled = !working,
        kind = GbButtonKind.Secondary,
    )
    Text(
        stringResource(R.string.adb_daemon_note),
        color = TextSecondary,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
@Suppress("FunctionNaming")
private fun DaemonActionDialog(
    action: DaemonAction,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(action.title)) },
        text = { Text(stringResource(action.body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(action.confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}
