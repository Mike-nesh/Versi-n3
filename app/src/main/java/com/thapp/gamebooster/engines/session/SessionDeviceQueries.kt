package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.R

import android.os.BatteryManager
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus

private const val MAX_ANDROID_USER_ID = 99_999
private const val MAX_CHARGING_CURRENT_MICROAMPS = 1_500_000L
private const val MAX_THERMAL_ZONES = 24
private const val MIN_VALID_MILLIDEGREES = -40_000L
private const val MAX_VALID_MILLIDEGREES = 200_000L
private const val MAX_THERMAL_ZONE_NAME_LENGTH = 80
private const val MILLIDEGREES_PER_CELSIUS = 1000.0
private const val PROC_STAT_NICE_INDEX = 16
private const val PROC_STAT_START_TIME_INDEX = 19

internal suspend fun SessionTuningEngine.currentUser(): Int {
    val result = command("am get-current-user", false)
    return result.stdout.trim().toIntOrNull()?.takeIf { result.isSuccess && it in 0..MAX_ANDROID_USER_ID }
        ?: error(context.getString(R.string.session_message_could_not_identify_the_android_user_no_changes_are_appl_76))
}

internal suspend fun SessionTuningEngine.chargingChanges(): List<Pair<String, String>> {
    require(android.os.Build.DEVICE == "garnet" && android.os.Build.MODEL == "23122PCD1G") {
        context.getString(R.string.session_message_the_current_adapter_is_identified_only_for_poco_x6_2312_77)
    }
    require(context.getSystemService(BatteryManager::class.java)?.isCharging == true) { context.getString(R
        .string.session_message_connect_the_charger_to_limit_current_78) }
    require(boot() >= 0)
    val key = "/sys/class/power_supply/battery/constant_charge_current"
    val current = transport.read(key)?.toLongOrNull() ?: error(context.getString(R.string
        .session_message_no_readable_charging_current_in_microamps_79))
    return listOf(key to minOf(current, MAX_CHARGING_CURRENT_MICROAMPS).toString())
}

internal suspend fun SessionTuningEngine.deviceDiagnostic(number: Int, pkg: String): OperationReport {
    val detail = if (OperationId.fromLegacyNumber(number) == OperationId.LECTURA_COMPLETA_DE_SENSORES_TERMICOS) {
        val listing = command("ls -1 /sys/class/thermal/", false)
        check(listing.isSuccess) { context.getString(R.string
            .session_message_reading_thermal_zones_is_not_permitted_81) }
        val ids = listing.stdout.lineSequence().mapNotNull { Regex("thermal_zone([0-9]{1,3})").matchEntire(it
            .trim())?.groupValues?.get(1) }.take(MAX_THERMAL_ZONES).toList()
        val zones = ids.mapNotNull { id ->
            val name = command("cat /sys/class/thermal/thermal_zone$id/type", false)
            val temp = command("cat /sys/class/thermal/thermal_zone$id/temp", false)
            val milli = temp.stdout.trim().toLongOrNull()
            if (name.isSuccess && temp.isSuccess && milli != null &&
                milli in MIN_VALID_MILLIDEGREES..MAX_VALID_MILLIDEGREES) context.getString(
                R.string.session_message_1_s_2_s_c_84, name.stdout.trim().take(MAX_THERMAL_ZONE_NAME_LENGTH),
                    (milli / MILLIDEGREES_PER_CELSIUS)
                .toString()) else null
        }
        check(zones.isNotEmpty()) { context.getString(R.string
            .session_message_no_readable_sensors_with_valid_units_85) }
        context.getString(R.string.session_message_accessible_zones_up_to_24_not_guaranteed_to_include_all_86) +
            zones.joinToString("\n")
    } else {
        val processes = command("pidof $pkg", false)
        val pid = processes.stdout.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
        check(processes.isSuccess && pid != null && pid > 0) { context.getString(R.string
            .session_message_open_the_game_to_read_its_process_88) }
        fun fields(raw: String) = raw.substringAfterLast(") ", "").split(Regex("\\s+"))
        val first = command("cat /proc/$pid/stat", false)
        val oom = command("cat /proc/$pid/oom_score_adj", false)
        val second = command("cat /proc/$pid/stat", false)
        val a = fields(first.stdout); val b = fields(second.stdout)
        check(first.isSuccess && second.isSuccess && oom.isSuccess && a.size > PROC_STAT_START_TIME_INDEX &&
            b.size > PROC_STAT_START_TIME_INDEX &&
            a[PROC_STAT_START_TIME_INDEX] == b[PROC_STAT_START_TIME_INDEX]) { context.getString(
                R.string.session_message_the_process_changed_or_is_unreadable_92) }
        context.getString(R.string.session_message_pid_1_s_nice_2_s_oom_score_adj_3_s_starttime_4_s_read_o_93,
            (pid).toString(), (b[PROC_STAT_NICE_INDEX].toInt()).toString(), (oom.stdout.trim().toInt(
                )).toString(), b[PROC_STAT_START_TIME_INDEX])
    }
    return OperationReport.notExecuted(context.getString(R.string.session_message_diagnostics_1_s_94, (number)
        .toString()), context.getString(R.string.session_message_privileged_reading_without_writes_95), detail,
        verificationStatus = VerificationStatus.NOT_APPLICABLE)
}

internal suspend fun SessionTuningEngine.readHardware(path: String): String? =
    command("cat $path", true).takeIf { it.isSuccess }?.stdout?.trim()
