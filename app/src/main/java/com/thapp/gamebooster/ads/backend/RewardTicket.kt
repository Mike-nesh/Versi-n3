package com.thapp.gamebooster.ads.backend

data class RewardTicket(
    val intentId: String,
    val userId: String,
    val snapshot: RewardSnapshot,
)
