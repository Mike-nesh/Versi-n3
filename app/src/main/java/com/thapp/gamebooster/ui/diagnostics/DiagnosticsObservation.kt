package com.thapp.gamebooster.ui.diagnostics

import android.widget.Toast
import android.os.PowerManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.thapp.gamebooster.R
import com.thapp.gamebooster.compat.report.CompatibilityFormatter
import com.thapp.gamebooster.domain.models.compat.OemCompatibility
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.permissions.OemBackgroundGuide
import com.thapp.gamebooster.ui.design.components.GbSectionHeader
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.TextSecondary

@Composable
@Suppress("FunctionNaming")
internal fun ObserveDiagnostics(viewModel: DiagnosticsViewModel) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current
    LaunchedEffect(viewModel, context) {
        viewModel.uiEffect.collect { effect ->
            when (effect) {
                is DiagnosticsEffect.ShowMessage ->
                    Toast.makeText(context, effect.message, Toast.LENGTH_LONG).show()
            }
        }
    }
    LaunchedEffect(owner, viewModel) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.observeChanges()
        }
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun OemKeepAlivePanel(
    compatibility: OemCompatibility,
    formatter: CompatibilityFormatter,
) {
    val oemContext = LocalContext.current
    val batteryExempt by rememberBatteryOptimizationState()
    GbPanel(accent = BoosterCyan) {
        GbSectionHeader(compatibility.displayName)
        GbChoiceRow {
            GbBadge(formatter.oemVerificationState(compatibility), BoosterCyan)
            if (batteryExempt) {
                GbBadge(stringResource(R.string.diag_battery_opt_exempt), BoosterGreen)
            }
        }
        compatibility.notes.forEach {
            Text(it, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            stringResource(R.string.diag_oem_keepalive_hint),
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        if (!batteryExempt) {
            GbButton(
                stringResource(R.string.diag_battery_opt_action),
                { OemBackgroundGuide.openBatteryOptimizationExemption(oemContext) },
                kind = GbButtonKind.Secondary,
            )
        }
    }
}

@Composable
private fun rememberBatteryOptimizationState(): State<Boolean> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember {
        mutableStateOf(
            runCatching {
                context.getSystemService(PowerManager::class.java)
                    ?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false),
        )
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                state.value = runCatching {
                    context.getSystemService(PowerManager::class.java)
                        ?.isIgnoringBatteryOptimizations(context.packageName) == true
                }.getOrDefault(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return state
}
