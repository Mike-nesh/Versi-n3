package com.thapp.gamebooster.infrastructure.normal

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@AndroidEntryPoint
class TimedDndExpiryReceiver : BroadcastReceiver() {
    @Inject lateinit var engine: NormalActionsEngine
    @Inject lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        scope.launch(Dispatchers.IO) {
            try {
                engine.expireTimedDnd()?.let { schedule(context.applicationContext, it) }
            } finally {
                result.finish()
            }
        }
    }

    companion object {
        fun schedule(context: Context, expiresAtMillis: Long) {
            val operation = PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, TimedDndExpiryReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            context.getSystemService(AlarmManager::class.java)
                ?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, expiresAtMillis, operation)
        }
    }
}
