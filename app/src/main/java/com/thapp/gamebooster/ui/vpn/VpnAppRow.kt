@file:Suppress("MagicNumber")

package com.thapp.gamebooster.ui.vpn

import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import android.util.LruCache
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.AppNetPolicy
import com.thapp.gamebooster.core.net.ThrottlePreset
import com.thapp.gamebooster.ui.design.components.GbChoiceRow
import com.thapp.gamebooster.ui.design.visual.GbAvatar
import com.thapp.gamebooster.ui.design.components.GbBadge
import com.thapp.gamebooster.ui.design.components.GbButton
import com.thapp.gamebooster.ui.design.components.GbButtonKind
import com.thapp.gamebooster.ui.design.components.GbChip
import com.thapp.gamebooster.ui.design.components.GbPanel
import com.thapp.gamebooster.ui.design.components.GbSwitch
import com.thapp.gamebooster.ui.theme.BoosterAmber
import com.thapp.gamebooster.ui.theme.BoosterCyan
import com.thapp.gamebooster.ui.theme.BoosterGreen
import com.thapp.gamebooster.ui.theme.ModeRootRed
import com.thapp.gamebooster.ui.theme.TextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ICON_CACHE_MAX = 160
private const val ICON_PX = 84
private const val DEFAULT_CUSTOM_BPS = 65_536
private const val BYTES_PER_KB = 1024

private val vpnIconCache = LruCache<String, ImageBitmap>(ICON_CACHE_MAX)

internal data class VpnEnvFlags(
    val editable: Boolean,
    val vpnActive: Boolean,
    val forwardingAvailable: Boolean,
    val bandwidthShapingAvailable: Boolean,
    val hybridCertified: Boolean,
)

internal enum class VpnRuleFilter(@param:StringRes val labelRes: Int) {
    ALL(R.string.p6_vpn_filter_all),
    ACTIVE(R.string.p6_vpn_filter_active),
    BLOCKED(R.string.p6_vpn_filter_blocked),
    THROTTLED(R.string.p6_vpn_filter_throttled),
}

internal fun filterFirewallApps(
    allApps: List<VpnAppItem>,
    tab: VpnAppTab,
    rawQuery: String,
    ruleFilter: VpnRuleFilter,
): List<VpnAppItem> {
    val wantSystem = tab == VpnAppTab.SYSTEM
    val query = rawQuery.trim()
    return allApps.filter { app ->
        if (app.isSystem != wantSystem) return@filter false
        val ruleMatches = when (ruleFilter) {
            VpnRuleFilter.ALL -> true
            VpnRuleFilter.ACTIVE -> app.policy != AppNetPolicy.BYPASS
            VpnRuleFilter.BLOCKED -> app.policy == AppNetPolicy.BLOCK
            VpnRuleFilter.THROTTLED -> app.policy == AppNetPolicy.THROTTLE
        }
        if (!ruleMatches) return@filter false
        query.isEmpty() ||
            app.label.contains(query, ignoreCase = true) ||
            app.packageName.contains(query, ignoreCase = true)
    }
}

@Composable
@Suppress("FunctionNaming")
internal fun VpnAppCard(
    app: VpnAppItem,
    env: VpnEnvFlags,
    customDraft: String?,
    onIntent: (VpnContract.Intent) -> Unit,
) {
    var expanded by rememberSaveable(app.packageName) { mutableStateOf(false) }
    val policyColor = policyBadgeColor(app.policy)
    GbPanel(accent = if (app.policy != AppNetPolicy.BYPASS) policyColor else null) {
        Row(
            Modifier.fillMaxWidth().clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            VpnAppIcon(app.packageName, app.label)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    app.label,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    app.packageName,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                GbChoiceRow {
                    GbBadge(stringResource(policyTitleRes(app.policy)), policyColor)
                    if (app.isSystem) {
                        GbBadge(stringResource(R.string.diagnostic_system), BoosterAmber)
                    }
                    if (app.sharedUidPackageCount > 1) {
                        GbBadge(
                            stringResource(R.string.vpn_shared_uid_badge, app.sharedUidPackageCount),
                            BoosterCyan,
                        )
                    }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(R.string.vpn_hybrid_block_switch),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
                GbSwitch(
                    checked = app.isBlocked,
                    onCheckedChange = { onIntent(VpnContract.Intent.ToggleAppBlock(app.packageName, it)) },
                    activeColor = ModeRootRed,
                    enabled = env.editable && app.blockEligible,
                )
            }
        }
        if (!expanded) return@GbPanel
        VpnCompactPolicySelector(app, env, customDraft, onIntent)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VpnAppIcon(packageName: String, label: String) {
    val context = LocalContext.current
    val cached = vpnIconCache.get(packageName)
    val bitmap by produceState(initialValue = cached, packageName) {
        if (value == null) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    context.packageManager.getApplicationIcon(packageName)
                        .toBitmap(width = ICON_PX, height = ICON_PX)
                        .asImageBitmap()
                }.getOrNull()
            }
            if (loaded != null) {
                vpnIconCache.put(packageName, loaded)
                value = loaded
            }
        }
    }
    val shown = bitmap
    if (shown != null) {
        Image(
            bitmap = shown,
            contentDescription = label,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)),
            contentScale = ContentScale.Fit,
        )
    } else {
        GbAvatar(label = label, seed = packageName)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun VpnCompactPolicySelector(
    app: VpnAppItem,
    env: VpnEnvFlags,
    customDraft: String?,
    onIntent: (VpnContract.Intent) -> Unit,
) {
    if (!app.blockEligible) {
        Text(
            stringResource(R.string.vpn_block_scope_not_supported),
            style = MaterialTheme.typography.bodySmall,
            color = BoosterAmber,
        )
        return
    }
    val rows = listOf(
        AppNetPolicy.BYPASS to AppNetPolicy.ALLOW,
        AppNetPolicy.THROTTLE to AppNetPolicy.BLOCK,
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { (firstPolicy, secondPolicy) ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PolicyChoiceChip(firstPolicy, app.policy == firstPolicy, env.editable, Modifier.weight(1f)) {
                    onIntent(VpnContract.Intent.SetAppPolicy(app.packageName, firstPolicy))
                }
                PolicyChoiceChip(secondPolicy, app.policy == secondPolicy, env.editable, Modifier.weight(1f)) {
                    onIntent(VpnContract.Intent.SetAppPolicy(app.packageName, secondPolicy))
                }
            }
        }
    }
    if (app.policy != AppNetPolicy.BYPASS) {
        val description = policyDetailRes(app.policy, env)
        val warn = app.policy == AppNetPolicy.THROTTLE && !env.bandwidthShapingAvailable && !env.hybridCertified
        Text(
            stringResource(description),
            style = MaterialTheme.typography.bodySmall,
            color = if (warn) BoosterAmber else TextSecondary,
        )
        if (app.sharedUidPackageCount > 1) {
            Text(
                stringResource(R.string.vpn_shared_uid_note, app.sharedUidPackageCount),
                style = MaterialTheme.typography.labelSmall,
                color = BoosterCyan,
            )
        }
    }
    if (app.policy == AppNetPolicy.THROTTLE) {
        ThrottleControls(app, env.editable, customDraft, onIntent)
    }
}

@Composable
@Suppress("FunctionNaming")
private fun PolicyChoiceChip(
    policy: AppNetPolicy,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    GbChip(
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        label = {
            Text(
                text = stringResource(policyTitleRes(policy)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

@Composable
@Suppress("FunctionNaming")
private fun ThrottleControls(
    app: VpnAppItem,
    editable: Boolean,
    customDraft: String?,
    onIntent: (VpnContract.Intent) -> Unit,
) {
    Text(
        stringResource(R.string.vpn_hybrid_rate_label),
        style = MaterialTheme.typography.labelMedium,
        color = TextSecondary,
    )
    GbChoiceRow {
        ThrottlePreset.entries.forEach { preset ->
            val title = if (preset == ThrottlePreset.CUSTOM) {
                stringResource(R.string.vpn_hybrid_custom)
            } else {
                stringResource(R.string.vpn_hybrid_bytes_rate, (preset.bytesPerSecond ?: 0) / BYTES_PER_KB)
            }
            GbChip(
                selected = app.preset == preset,
                enabled = editable,
                onClick = { onIntent(VpnContract.Intent.SetThrottlePreset(app.packageName, preset)) },
                label = { Text(title, maxLines = 1) },
                modifier = Modifier.heightIn(min = 44.dp),
            )
        }
    }
    if (app.preset == ThrottlePreset.CUSTOM) {
        val textValue = customDraft
            ?: (app.customBytesPerSecond ?: ThrottlePreset.KB64.bytesPerSecond ?: DEFAULT_CUSTOM_BPS).toString()
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = textValue,
            onValueChange = { onIntent(VpnContract.Intent.UpdateCustomRateDraft(app.packageName, it)) },
            enabled = editable,
            label = { Text(stringResource(R.string.vpn_hybrid_custom_rate)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
        )
        GbButton(
            label = stringResource(R.string.vpn_hybrid_save_rate),
            onClick = { onIntent(VpnContract.Intent.SaveCustomRate(app.packageName)) },
            enabled = editable,
            kind = GbButtonKind.Secondary,
        )
    }
}

private fun policyTitleRes(policy: AppNetPolicy): Int = when (policy) {
    AppNetPolicy.BYPASS -> R.string.vpn_hybrid_mode_bypass
    AppNetPolicy.ALLOW -> R.string.vpn_hybrid_mode_allow
    AppNetPolicy.THROTTLE -> R.string.vpn_hybrid_mode_throttle
    AppNetPolicy.BLOCK -> R.string.vpn_hybrid_mode_block
}

private fun policyBadgeColor(policy: AppNetPolicy) = when (policy) {
    AppNetPolicy.BLOCK -> ModeRootRed
    AppNetPolicy.THROTTLE -> BoosterAmber
    AppNetPolicy.BYPASS -> BoosterCyan
    AppNetPolicy.ALLOW -> BoosterGreen
}

private fun policyDetailRes(policy: AppNetPolicy, env: VpnEnvFlags): Int = when (policy) {
    AppNetPolicy.BYPASS -> R.string.vpn_hybrid_mode_bypass_detail
    AppNetPolicy.ALLOW -> when {
        env.vpnActive && env.forwardingAvailable -> R.string.vpn_hybrid_hybrid_allow
        env.hybridCertified -> R.string.vpn_hybrid_mode_allow_certified
        else -> R.string.vpn_hybrid_mode_allow_detail
    }
    AppNetPolicy.THROTTLE -> when {
        env.vpnActive && env.bandwidthShapingAvailable -> R.string.vpn_hybrid_hybrid_throttle
        env.hybridCertified -> R.string.vpn_hybrid_mode_throttle_certified
        else -> R.string.vpn_hybrid_mode_throttle_detail
    }
    AppNetPolicy.BLOCK -> R.string.vpn_hybrid_mode_block_detail
}
