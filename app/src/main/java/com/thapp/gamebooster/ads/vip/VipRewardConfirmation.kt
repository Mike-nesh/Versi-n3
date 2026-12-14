package com.thapp.gamebooster.ads.vip

import com.thapp.gamebooster.R

import com.thapp.gamebooster.ads.backend.RewardTicket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal suspend fun VipManager.awaitConfirmation(ticket: RewardTicket): Boolean {
    for (wait in listOf(0L, 1000L, 2000L, 4000L, 8000L, 12000L)) {
        if (wait > 0L) delay(wait)
        val current = try {
            synchronizeRewardState(ticket.intentId)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            continue
        }
        if (current.intentState == "granted") return true
    }
    lastMessage = context.getString(R.string.rewards_message_confirmation_pending_open_vip_again_and_tap_refresh_you_57)
    refreshFromMemoryClock()
    return false
}
