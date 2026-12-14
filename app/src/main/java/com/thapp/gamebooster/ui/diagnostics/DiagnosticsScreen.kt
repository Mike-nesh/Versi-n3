package com.thapp.gamebooster.ui.diagnostics

import com.thapp.gamebooster.ui.navigation.Destination
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.domain.models.compat.FeatureAvailability
import com.thapp.gamebooster.domain.models.compat.FeatureSupport
import com.thapp.gamebooster.compat.report.CompatibilityFormatter
import com.thapp.gamebooster.compat.report.CompatibilityReport
import com.thapp.gamebooster.compat.report.HardwareTopologyFormatter
import com.thapp.gamebooster.compat.report.NetworkBackendFormatter
import com.thapp.gamebooster.ui.design.components.GbStatusPill
import com.thapp.gamebooster.ui.design.layout.AdaptivePair
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.layout.GbFeed
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.visual.GlyphIcon
import com.thapp.gamebooster.ui.design.components.GbMetricTile
import com.thapp.gamebooster.ui.design.components.GbNotice
import com.thapp.gamebooster.ui.design.layout.ScreenHeading
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.design.layout.fullItem
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterBlue
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.ModeNormalGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.TextSecondary

private enum class MatrixFilter(@param:StringRes val labelRes: Int) {
    ALL(R.string.diagnostic_all),
    SUPPORTED(R.string.diagnostic_supported_filter),
    SHELL(R.string.diagnostic_shell),
    ROOT(R.string.diagnostic_root),
    SPECIAL_PERMISSION(R.string.diagnostic_pending),
}

@Composable
@Suppress("FunctionNaming")
fun DiagnosticsRoute(
    onNavigate: (Destination) -> Unit,
    viewModel: DiagnosticsViewModel = hiltViewModel(),
) {
    val onOpenPermissions: () -> Unit = { onNavigate(Destination.PERMISSIONS) }
    val onOpenAdbWireless: () -> Unit = { onNavigate(Destination.ADB) }
    ObserveDiagnostics(viewModel)
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    DiagnosticsScreen(
        uiState = state,
        onRetry = { viewModel.onIntent(DiagnosticsIntent.Retry) },
        onExport = { viewModel.onIntent(DiagnosticsIntent.Export) },
        onOpenPermissions = onOpenPermissions,
        onOpenAdbWireless = onOpenAdbWireless,
    )
}

@Composable
@Suppress("FunctionNaming")
fun DiagnosticsScreen(
    uiState: DiagnosticsUiState,
    onRetry: () -> Unit,
    onExport: (() -> Unit)? = null,
    onOpenPermissions: () -> Unit = {},
    onOpenAdbWireless: () -> Unit = {},
) {
    when (uiState) {
        DiagnosticsUiState.Loading -> GbFeed {
            fullItem("heading") {
                ScreenHeading(
                    stringResource(R.string.ui_action_know_your_device_ec75c1),
                    stringResource(R.string.ui_action_diagnostics_040835),
                    stringResource(R.string.ui_action_reading_hardware_and_compatibility_ab0f58),
                )
            }
            fullItem("loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
        is DiagnosticsUiState.Error -> GbFeed {
            fullItem("heading") {
                ScreenHeading(
                    stringResource(R.string.ui_action_diagnostics_040835),
                    stringResource(R.string.ui_action_could_not_load_data_d894b5),
                    uiState.message,
                )
            }
            fullItem("retry") { GbButton(stringResource(R.string.common_retry), onRetry) }
        }
        is DiagnosticsUiState.Success -> SuccessContent(
            uiState = uiState,
            onRetry = onRetry,
            onExport = onExport,
            onOpenPermissions = onOpenPermissions,
            onOpenAdbWireless = onOpenAdbWireless,
        )
    }
}

@Composable
@Suppress("FunctionNaming", "LongMethod")
private fun SuccessContent(
    uiState: DiagnosticsUiState.Success,
    onRetry: () -> Unit,
    onExport: (() -> Unit)?,
    onOpenPermissions: () -> Unit,
    onOpenAdbWireless: () -> Unit,
) {
    val context = LocalContext.current
    val formatter = remember(context) { CompatibilityFormatter(context) }
    val networkFormatter = remember(context) { NetworkBackendFormatter(context) }
    val topologyFormatter = remember(context) { HardwareTopologyFormatter(context) }
    val profile = uiState.deviceProfile
    val compatibility = uiState.oemCompatibility
    val report = uiState.report
    var selected by rememberSaveable { mutableStateOf(MatrixFilter.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val features = remember(compatibility.supportedFeatures) {
        compatibility.supportedFeatures.values.toList()
    }
    val filtered = remember(features, selected, searchQuery, formatter) {
        val trimmed = searchQuery.trim()
        features.filter { item ->
            val categoryMatch = when (selected) {
                MatrixFilter.ALL -> true
                MatrixFilter.SUPPORTED -> item.support == FeatureSupport.SUPPORTED
                MatrixFilter.SHELL -> item.support == FeatureSupport.REQUIRES_SHELL
                MatrixFilter.ROOT -> item.support == FeatureSupport.REQUIRES_ROOT
                MatrixFilter.SPECIAL_PERMISSION -> item.support in listOf(
                    FeatureSupport.OEM_ONLY,
                    FeatureSupport.UNVERIFIED,
                )
            }
            categoryMatch && (trimmed.isEmpty() ||
                formatter.featureName(item.featureId).contains(trimmed, ignoreCase = true) ||
                item.reason.contains(trimmed, ignoreCase = true))
        }
    }
    val metrics = buildHardwareMetrics(formatter, uiState)

    GbFeed(minCardWidth = 300.dp) {
        fullItem("heading") {
            ScreenHeading(
                stringResource(R.string.ui_action_know_your_device_ec75c1),
                stringResource(R.string.ui_action_diagnostics_040835),
                formatter.deviceName(profile),
            )
        }
        fullItem("actions") {
            AdaptivePair(
                first = {
                    GbButton(stringResource(R.string.ui_action_refresh_reading_e03939), onRetry, kind = GbButtonKind.Secondary)
                },
                second = {
                    GbButton(
                        label = stringResource(R.string.ui_action_share_diagnostics_224e40),
                        onClick = { onExport?.invoke() },
                        enabled = onExport != null && report != null,
                    )
                },
            )
        }
        fullItem("access") {
            DiagnosticsAccessCard(
                uiState = uiState,
                formatter = formatter,
                networkFormatter = networkFormatter,
                supportedCount = features.count { it.support == FeatureSupport.SUPPORTED },
                totalCount = features.size,
                onOpenPermissions = onOpenPermissions,
                onOpenAdbWireless = onOpenAdbWireless,
            )
        }
        fullItem("hardware_heading") {
            GbSectionHeader(stringResource(R.string.ui_action_hardware_and_system_9b926f))
        }
        items(metrics, key = { it.first }, contentType = { "diag_metric" }) { (label, value) ->
            GbMetricTile(label, value, Modifier.fillMaxWidth())
        }
        item("topology") {
            GbPanel {
                GbSectionHeader(stringResource(R.string.topology_title))
                Text(
                    topologyFormatter.format(profile),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
        }
        report?.let { fullReport ->
            item("display_and_kernel") {
                DiagnosticsDisplayKernelCard(fullReport)
            }
        }
        uiState.networkBackend?.let { network ->
            item("network_probe") {
                GbPanel {
                    GbSectionHeader(stringResource(R.string.probe_title))
                    Text(
                        networkFormatter.network(network),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
            }
        }
        item("oem") { OemKeepAlivePanel(compatibility, formatter) }
        fullItem("filters") {
            DiagnosticsMatrixToolbar(
                selected = selected,
                onSelect = { selected = it },
                searchQuery = searchQuery,
                onSearchChange = { searchQuery = it },
            )
        }
        if (filtered.isEmpty()) {
            fullItem("empty") { GbNotice(stringResource(R.string.ui_action_no_checks_in_this_category_68696b)) }
        }
        items(filtered, key = { it.featureId.name }, contentType = { "diag_feature" }) { item ->
            DiagnosticsFeatureCard(
                item = item,
                title = formatter.featureName(item.featureId),
                onOpenPermissions = onOpenPermissions,
                onOpenAdbWireless = onOpenAdbWireless,
            )
        }
    }
}

@Composable
private fun buildHardwareMetrics(
    formatter: CompatibilityFormatter,
    uiState: DiagnosticsUiState.Success,
): List<Pair<String, String>> {
    val profile = uiState.deviceProfile
    val base = mutableListOf(
        stringResource(R.string.diagnostic_android) to formatter.androidVersion(profile),
        stringResource(R.string.diagnostic_processor) to formatter.socName(profile),
        stringResource(R.string.diagnostic_total_ram) to formatter.totalMemory(profile),
        stringResource(R.string.diagnostic_gpu) to formatter.gpuRenderer(profile),
        stringResource(R.string.diagnostic_rom) to formatter.romName(profile),
        stringResource(R.string.diagnostic_abis) to formatter.supportedAbis(profile),
        stringResource(R.string.diagnostic_kernel) to formatter.kernelVersion(profile),
    )
    uiState.report?.displayCapabilities?.let { display ->
        val pair = stringResource(
            R.string.p6_diag_rate_pair,
            display.currentRefreshRateHz.toInt().toString(),
            display.maxRefreshRateHz.toInt().toString(),
        )
        base += stringResource(R.string.p6_diag_display_rate) to
            listOfNotNull(pair, display.ratesSummary).joinToString("\n")
    }
    return base
}

@Composable
@Suppress("FunctionNaming", "LongParameterList")
private fun DiagnosticsAccessCard(
    uiState: DiagnosticsUiState.Success,
    formatter: CompatibilityFormatter,
    networkFormatter: NetworkBackendFormatter,
    supportedCount: Int,
    totalCount: Int,
    onOpenPermissions: () -> Unit,
    onOpenAdbWireless: () -> Unit,
) {
    val mode = uiState.authorizationState.mode
    val modeColor = when (mode) {
        AuthorizationMode.ROOT_DIRECT -> ModeRootRed
        AuthorizationMode.SHELL_LEGACY, AuthorizationMode.SHELL_TLS -> BoosterBlue
        AuthorizationMode.NORMAL, AuthorizationMode.UNAVAILABLE -> ModeNormalGreen
    }
    GbPanel(accent = modeColor) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            GbBadge(formatter.authorizationMode(mode), modeColor)
            if (totalCount > 0) {
                GbBadge(
                    stringResource(R.string.settings_diag_features_value, supportedCount, totalCount),
                    BoosterGreen,
                )
            }
        }
        if (totalCount > 0) {
            LinearProgressIndicator(
                progress = { supportedCount.toFloat() / totalCount },
                modifier = Modifier.fillMaxWidth(),
                color = BoosterGreen,
            )
        }
        Text(uiState.authorizationState.details, style = MaterialTheme.typography.bodyMedium)
        Text(
            networkFormatter.authorization(uiState.authorizationState),
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        if (mode == AuthorizationMode.NORMAL || mode == AuthorizationMode.UNAVAILABLE) {
            AdaptivePair(
                first = {
                    GbButton(stringResource(R.string.common_open_adb_assistant), onOpenAdbWireless, kind = GbButtonKind.Secondary)
                },
                second = {
                    GbButton(stringResource(R.string.ui_action_permissions_73214b), onOpenPermissions, kind = GbButtonKind.Secondary)
                },
            )
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun DiagnosticsDisplayKernelCard(report: CompatibilityReport) {
    val display = report.displayCapabilities
    GbPanel {
        GbSectionHeader(stringResource(R.string.p6_diag_display_kernel_title))
        GbChoiceRow {
            GbBadge(display.currentResolution, BoosterCyan)
            GbBadge(stringResource(R.string.p6_diag_ltpo_badge, display.ltpoAssessment.name), BoosterCyan)
        }
        if (display.supportedRatesHz.isNotEmpty()) {
            val ratesText = display.supportedRatesHz
                .map { rate -> stringResource(R.string.p6_diag_hz_value, rate.toInt().toString()) }
                .joinToString()
            Text(
                stringResource(R.string.p6_diag_supported_rates, ratesText),
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )
        }
        Text(display.lockSummary, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        Text(report.kernelLockStatus.summary, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun DiagnosticsMatrixToolbar(
    selected: MatrixFilter,
    onSelect: (MatrixFilter) -> Unit,
    searchQuery: String,
    onSearchChange: (String) -> Unit,
) {
    GbPanel {
        GbSectionHeader(
            stringResource(R.string.ui_action_compatibility_checks_87d270),
            stringResource(R.string.ui_action_device_readings_are_indicative_each_settin_e96e8b),
        )
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            label = { Text(stringResource(R.string.p6_diag_search_checks)) },
            singleLine = true,
            leadingIcon = { GlyphIcon(BoosterGlyph.SEARCH) },
            trailingIcon = if (searchQuery.isNotEmpty()) {
                {
                    TextButton(onClick = { onSearchChange("") }) {
                        Text(stringResource(R.string.p6_clear_search))
                    }
                }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth(),
        )
        GbChoiceRow {
            MatrixFilter.entries.forEach { filter ->
                GbChip(
                    selected = selected == filter,
                    onClick = { onSelect(filter) },
                    label = { Text(stringResource(filter.labelRes)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionNaming")
private fun DiagnosticsFeatureCard(
    item: FeatureAvailability,
    title: String,
    onOpenPermissions: () -> Unit,
    onOpenAdbWireless: () -> Unit,
) {
    GbPanel(
        accent = when (item.support) {
            FeatureSupport.SUPPORTED -> BoosterGreen
            FeatureSupport.REQUIRES_SHELL, FeatureSupport.REQUIRES_ROOT -> BoosterAmber
            else -> null
        },
    ) {
        GbStatusPill(item.support)
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(item.reason, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.ui_action_verification_1_s_73258b, item.verificationMethod),
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        when (item.support) {
            FeatureSupport.REQUIRES_SHELL -> GbButton(
                label = stringResource(R.string.common_open_adb_assistant),
                onClick = onOpenAdbWireless,
                kind = GbButtonKind.Secondary,
            )
            FeatureSupport.REQUIRES_ROOT -> GbButton(
                label = stringResource(R.string.ui_action_permissions_73214b),
                onClick = onOpenPermissions,
                kind = GbButtonKind.Secondary,
            )
            else -> Unit
        }
    }
}
