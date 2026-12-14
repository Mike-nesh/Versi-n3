package com.thapp.gamebooster.session.reminders

import com.thapp.gamebooster.ui.navigation.Destination
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.thapp.gamebooster.MainActivity
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.persistence.normal.NormalPreferencesStore
import com.thapp.gamebooster.session.SessionState
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Singleton
class BreakReminderEngine @Inject constructor(@ApplicationContext private val context: Context) {
    data class ConfigurationResult(val saved: Boolean, val scheduled: Boolean, val details: String)
    private val lock = Any()
    private val prefs by lazy { context.getSharedPreferences(NormalPreferencesStore.PREFS_FILE_NAME, Context
        .MODE_PRIVATE) }
    private var ownerScope: CoroutineScope? = null
    private var job: Job? = null
    private var sessionKey: String? = null
    private var gameLabel: String = context.getString(R.string.reminder_message_game_0)
    private var sessionActive = false
    private var startedElapsed = 0L
    private var timerEpoch = 0L
    @Volatile var lastDeliveryStatus: String = context.getString(R.string.reminder_message_no_reminder_requested_1)
        private set

    fun attach(scope: CoroutineScope) = synchronized(lock) {
        ownerScope = scope
        reschedule()
    }

    fun detach() = synchronized(lock) {
        ++timerEpoch
        job?.cancel()
        job = null
        ownerScope = null
        sessionKey = null
        sessionActive = false
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    fun onSessionChanged(state: SessionState) = synchronized(lock) {
        if (state is SessionState.Active) {
            val key = "${state.packageName}:${state.startedAtMillis}"
            if (key != sessionKey) {
                sessionKey = key
                startedElapsed = SystemClock.elapsedRealtime()
                ++timerEpoch
                job?.cancel(); job = null
            }
            gameLabel = state.gameLabel
            sessionActive = true
        } else {
            sessionActive = false
            ++timerEpoch
            job?.cancel(); job = null
            if (state is SessionState.Idle) { sessionKey = null }
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
        reschedule()
    }

    fun configureBreakInterval(intervalMinutes: Int): ConfigurationResult = synchronized(lock) {
        if (!BreakReminderSchedule.isValidInterval(intervalMinutes)) {
            return@synchronized ConfigurationResult(false, false, context.getString(R.string
                .reminder_message_choose_1_to_240_minutes_or_0_to_turn_reminders_off_2))
        }
        val saved = prefs.edit().putInt(KEY_INTERVAL, intervalMinutes)
            .putBoolean(KEY_ENABLED, intervalMinutes > 0).commit()
        if (!saved) return@synchronized ConfigurationResult(false, false, context.getString(R.string
            .reminder_message_could_not_save_the_settings_3))
        startedElapsed = SystemClock.elapsedRealtime()
        ++timerEpoch
        job?.cancel(); job = null
        if (intervalMinutes == 0) context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        reschedule()
        val scheduled = job?.isActive == true
        val details = when {
            intervalMinutes == 0 -> context.getString(R.string.reminder_message_reminders_disabled_and_timer_canceled_4)
            !notificationsAllowed() -> context.getString(R.string
                .reminder_message_interval_saved_allow_notifications_and_check_the_channe_5)
            scheduled -> context.resources.getQuantityString(R.plurals.reminder_active_interval,
                intervalMinutes, intervalMinutes)
            else -> context.getString(R.string
                .reminder_message_interval_saved_for_the_next_monitored_session_no_sessio_7)
        }
        ConfigurationResult(true, scheduled, details)
    }

    private fun notificationsAllowed(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission
            .POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun reschedule() {
        if (job?.isActive == true) return
        val scope = ownerScope ?: return
        if (!sessionActive || !prefs.getBoolean(KEY_ENABLED, false)) return
        val interval = prefs.getInt(KEY_INTERVAL, 0)
        if (interval !in 1..240 || !notificationsAllowed()) return
        val key = sessionKey ?: return
        val ticket = ++timerEpoch
        var due = nextDueAt(SystemClock.elapsedRealtime(), interval)
        job = scope.launch {
            while (true) {
                val wait = synchronized(lock) { (due - SystemClock.elapsedRealtime()).coerceAtLeast(0L) }
                delay(wait)
                val keepGoing = synchronized(lock) {
                    if (ticket != timerEpoch || !sessionActive || sessionKey != key || !notificationsAllowed()) false
                    else {
                        val now = SystemClock.elapsedRealtime()
                        if (now >= due) {
                            requestNotification()
                            due = nextDueAt(now, interval)
                        }
                        true
                    }
                }
                if (!keepGoing) break
            }
        }
    }

    private fun nextDueAt(now: Long, intervalMinutes: Int): Long =
        now + BreakReminderSchedule.delayUntilNext(now - startedElapsed, intervalMinutes)

    private fun requestNotification() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, context.getString(R.string
                    .reminder_message_break_reminders_8), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = context.getString(R.string
                        .reminder_message_optional_reminders_during_a_gaming_session_9)
                    setShowBadge(false)
                })
            }
            val contentIntent = PendingIntent.getActivity(context, 1201, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_DESTINATION, Destination.HOME.name)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(context.getString(R.string.reminder_message_time_for_a_break_10))
                .setContentText(context.getString(R.string
                    .reminder_message_you_have_played_another_interval_in_1_s_consider_taking_11, gameLabel))
                .setContentIntent(contentIntent).setAutoCancel(true).setOnlyAlertOnce(false).build())
            lastDeliveryStatus = context.getString(R.string
                .reminder_message_notification_requested_visibility_depends_on_android_no_12)
        } catch (exception: Exception) {
            lastDeliveryStatus = context.getString(R.string
                .reminder_message_could_not_request_the_reminder_1_s_13, exception.javaClass.simpleName)
        }
    }

    companion object {
        private const val KEY_INTERVAL = "break_reminder_interval_min"

        private const val KEY_ENABLED = "break_reminder_enabled_v1"
        private const val CHANNEL_ID = "gamebooster_break_reminders"
        private const val NOTIFICATION_ID = 1201
    }
}
