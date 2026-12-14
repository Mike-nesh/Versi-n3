package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.engines.dnd.hasNotificationPolicyAccess
import com.thapp.gamebooster.R

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.notification.Condition
import com.thapp.gamebooster.MainActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import androidx.core.net.toUri

@Singleton
@android.annotation.SuppressLint("UseKtx")
class SessionDnd @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private val condition = "condition://${context.packageName}/gaming-session".toUri()
    private val prefs = context.getSharedPreferences("session_dnd_recovery", Context.MODE_PRIVATE)

    fun hasPending(): Boolean = prefs.getBoolean("pending", false)

    @Suppress("DEPRECATION")
    fun enable(interruptionFilter: Int = NotificationManager.INTERRUPTION_FILTER_PRIORITY): TuningOutcome {
        val nm = manager ?: return TuningOutcome(false, false, context.getString(R.string
            .access_message_do_not_disturb_is_unavailable_12))
        if (!context.hasNotificationPolicyAccess()) return TuningOutcome(false, false, context.getString(R.string
            .access_message_grant_do_not_disturb_access_in_permissions_13))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return TuningOutcome(false, false, context.getString(
            R.string.access_message_do_not_disturb_is_unavailable_12))
        check(prefs.edit().putBoolean("pending", true).commit())

        val own = nm.automaticZenRules.filterValues { it.conditionId == condition }
        val existingId = own.keys.firstOrNull()
        val ruleName = if (interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS) {
            context.getString(R.string.access_message_gamebooster_focus_alarms_only_14)
        } else {
            context.getString(R.string.access_message_gamebooster_gaming_session_15)
        }

        val id = if (existingId != null) {
            val updatedRule = AutomaticZenRule(
                ruleName,
                null,
                ComponentName(context, MainActivity::class.java),
                condition,
                null,
                interruptionFilter,
                true,
            )
            nm.updateAutomaticZenRule(existingId, updatedRule)
            existingId
        } else {
            nm.addAutomaticZenRule(
                AutomaticZenRule(
                    ruleName,
                    null,
                    ComponentName(context, MainActivity::class.java),
                    condition,
                    null,
                    interruptionFilter,
                    true,
                ),
            )
        }

        nm.setAutomaticZenRuleState(id, Condition(condition, context.getString(R.string
            .access_message_gaming_session_16), Condition.STATE_TRUE))
        val registered = nm.getAutomaticZenRule(id)?.let { it.isEnabled && it
            .interruptionFilter == interruptionFilter } == true

        return TuningOutcome(
            verified = registered,
            pending = true,
            detail = if (registered) {
                context.getString(R.string.access_message_session_do_not_disturb_rule_enabled_and_verified_it_wil_17)
            } else {
                context.getString(R.string.access_message_could_not_verify_the_do_not_disturb_rule_recovery_is_pe_18)
            },
        )
    }

    fun restore(): TuningOutcome {
        if (!hasPending()) return TuningOutcome(true, false, context.getString(R.string
            .access_message_no_session_rule_awaiting_recovery_19))
        val nm = manager ?: return TuningOutcome(false, true, context.getString(R.string
            .access_message_notificationmanager_is_unavailable_20))
        if (!context.hasNotificationPolicyAccess()) return TuningOutcome(false, true, context.getString(R.string
            .access_message_grant_do_not_disturb_access_to_remove_the_pending_rule_21))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return TuningOutcome(false, true, context.getString(R
            .string.access_message_do_not_disturb_is_unavailable_12))
        nm.automaticZenRules.filterValues { it.conditionId == condition }.keys.forEach { id ->
            nm.setAutomaticZenRuleState(id, Condition(condition, context.getString(R.string
                .access_message_session_ended_22), Condition.STATE_FALSE))
            nm.removeAutomaticZenRule(id)
        }
        val restored = nm.automaticZenRules.values.none { it.conditionId == condition }
        if (restored) check(prefs.edit().remove("pending").commit())
        return TuningOutcome(
            verified = restored,
            pending = !restored,
            detail = if (restored) {
                context.getString(R.string.access_message_session_rule_removed_other_rules_were_preserved_23)
            } else {
                context.getString(R.string.access_message_do_not_disturb_recovery_pending_24)
            },
        )
    }
}
