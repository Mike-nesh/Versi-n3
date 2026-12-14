package com.thapp.gamebooster.ui.boost.components

import androidx.compose.foundation.clickable
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import com.thapp.gamebooster.ui.design.components.GbChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.operation.CatalogTextKey
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.ui.boost.catalog.ActionLevelFilter
import com.thapp.gamebooster.ui.boost.catalog.CatalogActionItem
import com.thapp.gamebooster.ui.boost.catalog.CatalogOption
import com.thapp.gamebooster.ui.design.components.GbDialog
import com.thapp.gamebooster.ui.design.components.GbReportCard
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.components.GbNoticeKind
import com.thapp.gamebooster.ui.design.components.GbSwitch
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGold
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.TextSecondary
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

private val ONE_SHOT_OPERATIONS = setOf(
    OperationId.WHITELIST_DE_USUARIO_APPS_QUE_NUNCA_SE_TOCAN,
    OperationId.MODO_SOLO_ESTE_JUEGO_SCREEN_PINNING,
    OperationId.MODO_BATERIA_CRITICA_DESACTIVA_BOOSTS_SI_15,
    OperationId.LECTURA_COMPLETA_DE_SENSORES_TERMICOS,
    OperationId.METRICAS_EXACTAS_DE_FRAMETIME_JANK_P95_P99,
    OperationId.LECTURA_REAL_DE_PRIORIDADES_NICE_OOM_SCORE_ADJ,
    OperationId.SNAPSHOT_Y_ROLLBACK_AUTOMATICO_EN_BOOT_EMERGENCY,
    OperationId.AIRPLANE_SETTINGS,
    OperationId.CONNECTION_DIAGNOSTIC,
    OperationId.PERMISSION_DIAGNOSTIC,
    OperationId.GAME_DIAGNOSTIC,
    OperationId.THERMAL_DIAGNOSTIC,
)

private val SHELL_MODES = setOf(AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS)

@Immutable
data class FunctionRowEnvironment(
    val report: OperationReport? = null,
    val pendingRecovery: Boolean = false,
    val released: Boolean = false,
    val isWorking: Boolean = false,
    val working: Boolean = false,
    val vipUnlocked: Boolean = true,
    val enabled: Boolean = true,
    val activeMode: AuthorizationMode = AuthorizationMode.NORMAL,
    val rootReady: Boolean = false,
    val shellReady: Boolean = false,
    val supportedRefreshRates: List<Int> = emptyList(),
    val refreshInEffect: Boolean = false,
)

@Immutable
data class FunctionRowCallbacks(
    val onExecute: (String?, Boolean) -> Unit,
    val onTurnOff: () -> Unit = {},
    val onLockedClick: () -> Unit = {},
    val onResolveRequirement: () -> Unit = {},
)

private data class FunctionRowUiSpec(
    val options: List<CatalogOption>,
    val locked: Boolean,
    val channelReady: Boolean,
    val reason: String?,
    val oneShot: Boolean,
    val active: Boolean,
    val canTurnOff: Boolean,
    val explicitNotice: String?,
    val levelColor: androidx.compose.ui.graphics.Color,
    val statusText: String,
)

@Composable
@Suppress("FunctionNaming")
fun FunctionRow(
    item: CatalogActionItem,
    environment: FunctionRowEnvironment,
    callbacks: FunctionRowCallbacks,
    modifier: Modifier = Modifier,
) {
    var editing by rememberSaveable(item.number) { mutableStateOf(false) }
    var confirm by rememberSaveable(item.number) { mutableStateOf(false) }
    var requestedValue by rememberSaveable(item.number) { mutableStateOf<String?>(null) }

    var expanded by rememberSaveable(item.number) { mutableStateOf(false) }
    val spec = rememberRowUiSpec(item, environment)
    val submit: (String?) -> Unit = { value ->
        requestedValue = value
        expanded = true
        editing = false
        if (spec.explicitNotice != null) confirm = true else callbacks.onExecute(value, false)
    }
    val activate = {
        activateFunctionRow(
            hasEditor = spec.options.isNotEmpty() || item.descriptor.inputKind != null,
            spec = spec,
            enabled = environment.enabled,
            callbacks = callbacks,
            onAction = { openEditor -> if (openEditor) editing = true else submit(null) },
        )
    }
    FunctionRowDialogs(
        item, spec.options, editing, confirm, spec.explicitNotice, !spec.locked && spec.reason == null,
        { editing = false }, submit,
        {
            confirm = false
            callbacks.onExecute(requestedValue, true)
        },
        { confirm = false },
    )
    GbPanel(modifier, accent = if (spec.active) BoosterGreen else spec.levelColor) {
        Column(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
            FunctionRowHeader(item, spec, environment.working, environment.isWorking, activate, callbacks.onTurnOff)
        }
        if (expanded) {
            Text(item.mechanism, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            FunctionRowBody(item, spec, environment.report, environment.isWorking, callbacks, submit)
        }
    }
}

private fun activateFunctionRow(
    hasEditor: Boolean,
    spec: FunctionRowUiSpec,
    enabled: Boolean,
    callbacks: FunctionRowCallbacks,
    onAction: (openEditor: Boolean) -> Unit,
) {
    when {
        spec.locked -> callbacks.onLockedClick()
        !enabled || !spec.channelReady -> callbacks.onResolveRequirement()
        else -> onAction(hasEditor)
    }
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun FunctionRowBody(
    item: CatalogActionItem,
    spec: FunctionRowUiSpec,
    report: OperationReport?,
    isWorking: Boolean,
    callbacks: FunctionRowCallbacks,
    onSubmit: (String?) -> Unit,
) {
    spec.reason?.let { GbNotice(it, kind = GbNoticeKind.Warning) }
    if (spec.locked) {
        GbNotice(text = stringResource(R.string.screen_requires_vip), accent = BoosterGold)
        GbButton(
            label = stringResource(R.string.controls_unlock_vip_ad),
            onClick = callbacks.onLockedClick,
            kind = GbButtonKind.Secondary,
        )
    }
    if (spec.options.isNotEmpty() && item.blockReason == null && !spec.locked) {
        FunctionRowOptions(spec.options, report, spec.active, isWorking, onSubmit)
    }
    report?.let { currentReport ->
        FunctionRowReportSection(
            itemNumber = item.number,
            report = currentReport,
        )
    }
}

@Composable
private fun rememberRowUiSpec(item: CatalogActionItem, environment: FunctionRowEnvironment): FunctionRowUiSpec {
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    return remember(
        item, environment.report, environment.pendingRecovery, environment.released, environment.working,
        environment.vipUnlocked, environment.enabled, environment.activeMode, environment.rootReady,
        environment.shellReady, environment.supportedRefreshRates, environment.refreshInEffect, configuration,
    ) { buildRowUiSpec(item, environment, resources) }
}

private fun buildRowUiSpec(
    item: CatalogActionItem,
    environment: FunctionRowEnvironment,
    resources: Resources,
): FunctionRowUiSpec {
    val options = if (item.operationId == OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE &&
        environment.supportedRefreshRates.isNotEmpty()
    ) {
        environment.supportedRefreshRates.filter { it > 0 }.distinct().sorted()
            .map { CatalogOption(it.toString(), "$it Hz") }
    } else {
        item.options
    }
    val locked = item.descriptor.requiresVip && !environment.vipUnlocked
    val channelReady = isChannelReadyForAction(item.level, environment)
    val oneShot = item.operationId in ONE_SHOT_OPERATIONS ||
        item.descriptor.manualWarning == CatalogTextKey.ONE_SHOT_CONFIRM_WARNING_268
    val reportApplied = !environment.released && environment.report?.isCurrentlyApplied == true
    val refreshOperation = item.operationId == OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE ||
        item.operationId == OperationId.FORZAR_90HZ_EQUILIBRADO ||
        item.operationId == OperationId.FORZAR_60HZ_AHORRO_TERMICO
    val confirmed = reportApplied && (!refreshOperation || environment.refreshInEffect)
    val active = !oneShot && (environment.pendingRecovery || (item.blockReason == null && confirmed))
    val reason = resolveReason(item, environment, resources, channelReady)
    val statusText = resources.getString(statusLabelRes(environment, locked, reason != null, active, oneShot))
    val explicitNotice = if (item.operationId == OperationId.BLOQUEAR_NOTIFICACIONES_DE_APPS_NO_JUEGO) {
        resources.getString(R.string.phase3_notification_irreversible_warning)
    } else {
        item.manualWarning
    }
    val levelColor = when (item.level) {
        ActionLevelFilter.NORMAL -> BoosterGreen
        ActionLevelFilter.ROOT -> ModeRootRed
        else -> BoosterBlue
    }
    return FunctionRowUiSpec(
        options = options,
        locked = locked,
        channelReady = channelReady,
        reason = reason,
        oneShot = oneShot,
        active = active,
        canTurnOff = environment.pendingRecovery,
        explicitNotice = explicitNotice,
        levelColor = levelColor,
        statusText = statusText,
    )
}

private fun resolveReason(
    item: CatalogActionItem,
    environment: FunctionRowEnvironment,
    resources: Resources,
    channelReady: Boolean,
): String? = when {
    item.blockReason != null -> item.blockReason
    !environment.enabled -> resources.getString(R.string.screen_requires_game)
    !channelReady -> resources.getString(
        if (item.level == ActionLevelFilter.ROOT) R.string.screen_requires_root
        else R.string.screen_requires_verified_shell_or_root,
    )
    else -> null
}

@StringRes
private fun statusLabelRes(
    environment: FunctionRowEnvironment,
    locked: Boolean,
    hasReason: Boolean,
    active: Boolean,
    oneShot: Boolean,
): Int = when {
    environment.working -> R.string.controls_working
    active -> R.string.common_on
    locked -> R.string.screen_requires_vip
    hasReason -> R.string.controls_requirement
    oneShot && environment.report?.wasVerified == true -> R.string.outcome_applied
    environment.report?.needsUserAttention == true -> R.string.controls_failed
    else -> R.string.common_off
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun FunctionRowDialogs(
    item: CatalogActionItem,
    options: List<CatalogOption>,
    editing: Boolean,
    confirm: Boolean,
    notice: String?,
    canConfirm: Boolean,
    onDismissEdit: () -> Unit,
    onSubmit: (String?) -> Unit,
    onConfirm: () -> Unit,
    onDismissConfirm: () -> Unit,
) {
    if (editing) FunctionValueDialog(item, options, onDismissEdit, onSubmit)
    if (confirm) {
        GbDialog(
            title = item.title,
            message = notice.orEmpty(),
            confirmLabel = stringResource(R.string.controls_activate),
            dismissLabel = stringResource(R.string.common_cancel),
            onConfirm = { if (canConfirm) onConfirm() else onDismissConfirm() },
            onDismiss = onDismissConfirm,
        )
    }
}

private fun isChannelReadyForAction(level: ActionLevelFilter, env: FunctionRowEnvironment): Boolean = when (level) {
    ActionLevelFilter.ROOT -> env.activeMode == AuthorizationMode.ROOT_DIRECT && env.rootReady
    ActionLevelFilter.SHELL -> (env.activeMode == AuthorizationMode.ROOT_DIRECT && env.rootReady) ||
        (env.activeMode in SHELL_MODES && env.shellReady)
    else -> true
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun FunctionRowHeader(
    item: CatalogActionItem,
    spec: FunctionRowUiSpec,
    working: Boolean,
    isWorking: Boolean,
    onActivate: () -> Unit,
    onTurnOff: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            GbChoiceRow {
                GbBadge(stringResource(item.level.labelRes), spec.levelColor)
                val badgeColor = when {
                    spec.active -> BoosterGreen
                    spec.locked -> BoosterGold
                    else -> TextSecondary
                }
                GbBadge(spec.statusText, badgeColor)
            }
            Text(item.title, style = MaterialTheme.typography.titleMedium)
        }
        when {
            working -> CircularProgressIndicator(Modifier.size(32.dp), color = BoosterCyan)
            spec.oneShot -> Button(
                onClick = onActivate,
                enabled = !isWorking && item.blockReason == null && !spec.locked,
            ) {
                Text(stringResource(R.string.workspace_run))
            }
            spec.active && !spec.canTurnOff -> GbBadge(spec.statusText, BoosterGreen)
            else -> GbSwitch(
                checked = spec.active,
                onCheckedChange = { wantOn ->
                    if (!wantOn && spec.active) onTurnOff() else onActivate()
                },
                enabled = !isWorking && (spec.active || (item.blockReason == null && !spec.locked)),
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun FunctionRowOptions(
    options: List<CatalogOption>,
    report: OperationReport?,
    active: Boolean,
    isWorking: Boolean,
    onSelect: (String) -> Unit,
) {
    GbChoiceRow {
        options.forEach { opt ->
            val isSelected = report?.newState?.contains(opt.value) == true && active
            GbChip(
                selected = isSelected,
                onClick = { if (!isWorking) onSelect(opt.value) },
                label = { Text(opt.label) },
                modifier = Modifier.heightIn(min = 40.dp),
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun FunctionRowReportSection(
    itemNumber: Int,
    report: OperationReport,
) {
    var details by rememberSaveable(itemNumber) { mutableStateOf(false) }
    GbNotice(
        text = report.newState,
        kind = if (report.wasVerified) GbNoticeKind.Success else GbNoticeKind.Warning,
    )
    TextButton({ details = !details }) {
        Text(stringResource(if (details) R.string.ui_hide_result else R.string.ui_show_result))
    }
    if (details) GbReportCard(report)
}
