package com.thapp.gamebooster.session.reminders

object BreakReminderSchedule {
    const val MIN_INTERVAL_MINUTES = 1
    const val MAX_INTERVAL_MINUTES = 240

    fun isValidInterval(minutes: Int): Boolean = minutes == 0 || minutes in MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES

    fun delayUntilNext(elapsedMillis: Long, intervalMinutes: Int): Long {
        require(intervalMinutes in MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES)
        val period = intervalMinutes.toLong() * 60_000L
        val elapsed = elapsedMillis.coerceAtLeast(0L)
        return period - elapsed % period
    }
}
