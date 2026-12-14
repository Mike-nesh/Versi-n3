package com.thapp.gamebooster.infrastructure.normal.actions

import com.thapp.gamebooster.R

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import com.thapp.gamebooster.infrastructure.persistence.normal.NormalPreferencesStore
import com.thapp.gamebooster.infrastructure.system_apis.ThermalStatusAdapter
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NormalPowerActions @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: NormalPreferencesStore,
    private val thermalStatus: ThermalStatusAdapter,
) {

    fun executeSingleGameKioskPinAdvisory(targetPackage: String): OperationReport {
        val am = context.getSystemService(ActivityManager::class.java)
        val lockTaskState = am?.lockTaskModeState ?: ActivityManager.LOCK_TASK_MODE_NONE
        val verified = store.putStringAndVerify(NormalPreferencesStore.KEY_KIOSK_PINNED_GAME, targetPackage)
        return store.buildVerifiedPrefReport(
            actionTitle = context.getString(R.string
                .legacy_message_normal_20_single_game_mode_assisted_screen_pinning_57),
            method = context.getString(R.string
                .legacy_message_activitymanager_getlocktaskmodestate_and_distraction_bl_58),
            previousState = context.getString(R.string.legacy_message_locktaskstate_1_s_59, (lockTaskState).toString()),
            newState = context.getString(R.string
                .legacy_message_game_preference_saved_this_action_did_not_pin_the_scree_60),
            verified = verified,
        )
    }

    fun evaluateBatteryCrisis(batteryLevelPercent: Int? = null): OperationReport {
        val actionTitle = context.getString(R.string.legacy_message_normal_21_check_battery_level_61)
        val bm = context.getSystemService(BatteryManager::class.java)
        if (batteryLevelPercent != null && batteryLevelPercent !in 0..100) {
            return OperationReport.notExecuted(actionTitle, "BatteryManager", context.getString(R.string
                .legacy_message_invalid_battery_level_supplied_63))
        }
        val realLevel = batteryLevelPercent
            ?: bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            ?: return OperationReport.notExecuted(
                actionTitle, "BatteryManager.BATTERY_PROPERTY_CAPACITY",
                context.getString(R.string.legacy_message_battery_level_unavailable_this_reading_cannot_confirm_o_65),
            )
        val isCrisis = realLevel <= CRITICAL_BATTERY_PERCENT

        return OperationReport(
            action = actionTitle,
            method = "BatteryManager.BATTERY_PROPERTY_CAPACITY ($realLevel%)",
            authorizationRequirement = OperationReport.AuthorizationRequirement.NORMAL,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = OperationReport.ExecutionOutcome.NOT_EXECUTED,
            verification = VerificationStatus.NOT_APPLICABLE,
            previousState = context.getString(R.string.legacy_message_current_battery_1_s_67, (realLevel).toString()),
            newState = if (isCrisis) {
                context.getString(R.string
                    .legacy_message_critical_battery_1_s_this_check_alone_does_not_block_in_68, (realLevel).toString())
            } else {
                context.getString(R.string
                    .legacy_message_battery_1_s_this_reading_cannot_confirm_protection_or_a_69, (realLevel).toString())
            },
            reversible = false,
            restoration = null,
            error = null,
        )
    }

    fun evaluateChargingThermalAdaptation(enable: Boolean = true): OperationReport {
        val actionTitle = context.getString(R.string.legacy_message_normal_22_check_charging_and_thermal_status_70)
        return if (!enable) {
            restoreChargingThermalReport(actionTitle)
        } else {
            applyChargingThermalReport(actionTitle)
        }
    }

    private fun restoreChargingThermalReport(actionTitle: String): OperationReport {
        val restored = restoreChargingAdaptation()
        val outcome = if (restored) {
            OperationReport.ExecutionOutcome.APPLIED
        } else {
            OperationReport.ExecutionOutcome.FAILED
        }
        return OperationReport(
            action = actionTitle,
            method = METHOD_CHARGING_THERMAL,
            authorizationRequirement = OperationReport.AuthorizationRequirement.NORMAL,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = outcome,
            verification = if (restored) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
            previousState = "active=true",
            newState = "active=false",
            reversible = false,
            restoration = OperationReport.RestorationOutcome(restored, "restored=$restored"),
            error = null,
        )
    }

    private fun applyChargingThermalReport(actionTitle: String): OperationReport {
        val bm = context.getSystemService(BatteryManager::class.java)
        val isCharging = bm?.isCharging ?: false
        val batteryPct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..PERCENT_MAX }
        val currentThermal = thermalStatus.current()
        val warm = isModerateOrHigherThermal(currentThermal)
        val strategy = resolveChargingStrategy(isCharging, warm)
        val brightnessCapped = if (isCharging && warm) applyPreventiveBrightnessCap() else false
        val saved = store.putBooleanAndVerify(KEY_CHARGING_THERMAL_ACTIVE, true) &&
            store.putStringAndVerify(KEY_CHARGING_STRATEGY, strategy)
        val outcome = if (saved) {
            OperationReport.ExecutionOutcome.APPLIED
        } else {
            OperationReport.ExecutionOutcome.FAILED
        }
        val previousSummary = context.getString(
            R.string.legacy_message_charging_1_s_thermal_status_2_s_72,
            isCharging.toString(),
            (currentThermal ?: -1).toString(),
        )
        return OperationReport(
            action = actionTitle,
            method = METHOD_CHARGING_THERMAL,
            authorizationRequirement = OperationReport.AuthorizationRequirement.NORMAL,
            compatibility = OperationReport.CompatibilityAssessment.SUPPORTED,
            execution = outcome,
            verification = if (saved) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
            previousState = previousSummary,
            newState = "strategy=$strategy, pct=${batteryPct ?: "?"}%, brightnessGuard=$brightnessCapped",
            reversible = true,
            restoration = null,
            error = null,
        )
    }

    private fun isModerateOrHigherThermal(currentThermal: Int?): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            currentThermal != null &&
            currentThermal >= PowerManager.THERMAL_STATUS_MODERATE

    private fun resolveChargingStrategy(isCharging: Boolean, warm: Boolean): String = when {
        isCharging && warm -> "CHARGING_PREVENTIVE_COOLING"
        isCharging -> "CHARGING_THERMAL_GUARD"
        else -> "BATTERY_THERMAL_WATCH"
    }

    private fun applyPreventiveBrightnessCap(): Boolean {
        if (!Settings.System.canWrite(context)) return false
        val resolver = context.contentResolver
        val prevMode = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 1)
        val prevVal = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, DEFAULT_BRIGHTNESS)
        val shouldCap = prevVal > PREVENTIVE_BRIGHTNESS_CAP && store.savePendingSettings(
            KEY_CHARGE_BRIGHTNESS_ACTIVE,
            mapOf(KEY_CHARGE_PREV_MODE to prevMode, KEY_CHARGE_PREV_VAL to prevVal),
        )
        return if (shouldCap) {
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, PREVENTIVE_BRIGHTNESS_CAP)
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1) == PREVENTIVE_BRIGHTNESS_CAP
        } else {
            false
        }
    }

    fun restoreChargingAdaptation(): Boolean {
        var ok = true
        if (store.getBoolean(KEY_CHARGE_BRIGHTNESS_ACTIVE, false) && Settings.System.canWrite(context)) {
            val resolver = context.contentResolver
            val prevMode = store.getInt(KEY_CHARGE_PREV_MODE, 1)
            val prevVal = store.getInt(KEY_CHARGE_PREV_VAL, DEFAULT_BRIGHTNESS)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, prevMode)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, prevVal)
            ok = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1) == prevVal &&
                store.clearPendingSettings(KEY_CHARGE_BRIGHTNESS_ACTIVE)
        }
        val cleared = store.putBooleanAndVerify(KEY_CHARGING_THERMAL_ACTIVE, false)
        return ok && cleared
    }

    fun hasPendingChargingAdaptation(): Boolean =
        store.getBoolean(KEY_CHARGING_THERMAL_ACTIVE, false) || store.getBoolean(KEY_CHARGE_BRIGHTNESS_ACTIVE, false)

    private companion object {
        const val METHOD_CHARGING_THERMAL = "BatteryManager.isCharging + PowerManager.currentThermalStatus"
        const val CRITICAL_BATTERY_PERCENT = 15
        const val PERCENT_MAX = 100
        const val DEFAULT_BRIGHTNESS = 128
        const val PREVENTIVE_BRIGHTNESS_CAP = 160
        const val KEY_CHARGING_THERMAL_ACTIVE = "normal_n22_active"
        const val KEY_CHARGING_STRATEGY = "normal_n22_strategy"
        const val KEY_CHARGE_BRIGHTNESS_ACTIVE = "normal_n22_brightness_active"
        const val KEY_CHARGE_PREV_MODE = "normal_n22_prev_mode"
        const val KEY_CHARGE_PREV_VAL = "normal_n22_prev_val"
    }
}
