package com.thapp.gamebooster.engines.vpn.policy

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.net.AppNetPolicy
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.core.net.ThrottlePreset
import com.thapp.gamebooster.core.result.AppError
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.infrastructure.persistence.normal.NormalPreferencesStore
import com.thapp.gamebooster.infrastructure.system_apis.WifiLowLatencyAdapter
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

@Singleton
class GameTrafficQosController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val wifiLowLatency: WifiLowLatencyAdapter,
    private val netPolicies: AppNetPolicyRepository,
    private val store: NormalPreferencesStore,
) {
    suspend fun prioritizeGameTraffic(gamePackage: String, enable: Boolean): OperationReport {
        val actionTitle = context.getString(R.string.cat_title_prioritize_game_traffic)
        return if (!enable) {
            disableQos(actionTitle)
        } else if (!AppNetRule.isValidPackage(gamePackage) || gamePackage == context.packageName) {
            OperationReport.notExecuted(
                action = actionTitle,
                method = METHOD_NAME,
                reason = context.getString(R.string.session_message_select_a_valid_package_2),
                verificationStatus = VerificationStatus.FAILED,
            )
        } else {
            enableQos(actionTitle, gamePackage)
        }
    }

    private suspend fun disableQos(actionTitle: String): OperationReport {
        val restored = restore()
        val outcome = if (restored) {
            OperationReport.ExecutionOutcome.APPLIED
        } else {
            OperationReport.ExecutionOutcome.FAILED
        }
        val verification = if (restored) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED
        return OperationReport(
            action = actionTitle,
            method = METHOD_NAME,
            authorizationRequirement = OperationReport.AuthorizationRequirement.NORMAL,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = outcome,
            verification = verification,
            previousState = "active",
            newState = "wifiLowLatency=${wifiLowLatency.held}",
            reversible = false,
            restoration = OperationReport.RestorationOutcome(restored, "restored=$restored"),
            error = if (restored) null else AppError.Unknown("Could not restore game traffic rule."),
        )
    }

    private suspend fun enableQos(actionTitle: String, gamePackage: String): OperationReport {
        val previousRule = netPolicies.readAppNetRules()[gamePackage]
        val beforeLowLatency = wifiLowLatency.held
        val savedPrev = persistPreviousRule(gamePackage, previousRule)
        if (!savedPrev) {
            return OperationReport.notExecuted(
                action = actionTitle,
                method = METHOD_NAME,
                reason = context.getString(R.string.controls_failed),
                verificationStatus = VerificationStatus.FAILED,
            )
        }
        netPolicies.resetPackagesToBypass(setOf(gamePackage))
        val onWifi = isWifiTransportActive()
        val lowLatencyAcquired = if (onWifi) wifiLowLatency.acquireForForegroundSession() else false
        val afterRule = netPolicies.readAppNetRules()[gamePackage]
        val bypassVerified = afterRule == null || afterRule.policy == AppNetPolicy.BYPASS
        val wifiReady = !onWifi || lowLatencyAcquired || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        val verified = bypassVerified && wifiReady
        val outcome = if (verified) {
            OperationReport.ExecutionOutcome.APPLIED
        } else {
            OperationReport.ExecutionOutcome.PARTIAL
        }
        return OperationReport(
            action = actionTitle,
            method = METHOD_NAME,
            authorizationRequirement = OperationReport.AuthorizationRequirement.NORMAL,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = outcome,
            verification = if (verified) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.NOT_VERIFIED,
            previousState = "wifiLowLatency=$beforeLowLatency, rule=${previousRule?.policy ?: AppNetPolicy.BYPASS}",
            newState = "wifiLowLatency=$lowLatencyAcquired, gameRule=BYPASS, wifi=$onWifi",
            reversible = true,
            restoration = null,
            error = null,
        )
    }

    private fun persistPreviousRule(gamePackage: String, previousRule: AppNetRule?): Boolean =
        store.putStringAndVerify(KEY_QOS_GAME, gamePackage) &&
            store.putStringAndVerify(KEY_QOS_PREV_RULE, encodeRule(previousRule)) &&
            store.putBooleanAndVerify(KEY_QOS_ACTIVE, true)

    suspend fun restore(): Boolean {
        wifiLowLatency.releaseWifiLowLatency()
        val gamePkg = store.getString(KEY_QOS_GAME, null)
        val encoded = store.getString(KEY_QOS_PREV_RULE, null)
        val decoded = gamePkg?.let { decodeRule(it, encoded) }
        var ok = true
        if (decoded != null && netPolicies.isCaptureEligible(decoded.packageName)) {
            ok = try {
                netPolicies.setRule(decoded)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
        if (ok) {
            store.putBooleanAndVerify(KEY_QOS_ACTIVE, false)
            store.removeKeyAndVerify(KEY_QOS_GAME)
            store.removeKeyAndVerify(KEY_QOS_PREV_RULE)
        }
        return ok && !wifiLowLatency.held
    }

    fun hasPendingQos(): Boolean = wifiLowLatency.held || store.getBoolean(KEY_QOS_ACTIVE, false)

    private fun isWifiTransportActive(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        return caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private fun encodeRule(rule: AppNetRule?): String = if (rule == null) {
        "NONE"
    } else {
        "${rule.policy.name}|${rule.preset.name}|${rule.customBytesPerSecond ?: -1}"
    }

    private fun decodeRule(pkg: String, encoded: String?): AppNetRule? {
        val parts = encoded?.takeIf { it.isNotBlank() && it != "NONE" }?.split('|')
        val policy = parts?.takeIf { it.size == RULE_PARTS_COUNT }
            ?.let { runCatching { AppNetPolicy.valueOf(it[0]) }.getOrNull() }
            ?.takeIf { it != AppNetPolicy.BYPASS }
        return if (parts != null && policy != null) {
            val preset = runCatching { ThrottlePreset.valueOf(parts[1]) }.getOrDefault(ThrottlePreset.KB64)
            val custom = parts[2].toIntOrNull()?.takeIf { it > 0 }
            AppNetRule(pkg, policy, preset, custom)
        } else {
            null
        }
    }

    private companion object {
        const val METHOD_NAME = "WifiManager(WIFI_MODE_FULL_LOW_LATENCY) + AppNetPolicy(BYPASS)"
        const val KEY_QOS_ACTIVE = "normal_n147_qos_active"
        const val KEY_QOS_GAME = "normal_n147_qos_game"
        const val KEY_QOS_PREV_RULE = "normal_n147_qos_prev_rule"
        const val RULE_PARTS_COUNT = 3
    }
}
