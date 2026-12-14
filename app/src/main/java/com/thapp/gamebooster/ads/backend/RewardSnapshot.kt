package com.thapp.gamebooster.ads.backend

data class RewardSnapshot(
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    val totalAds: Int,
    val adsToday: Int,
    val day: Long,
    val lastGrantMs: Long,
    val pendingIntentId: String?,
    val pendingUntilMs: Long,
    val intentState: String,
    val appVerified: Boolean,
    val deviceOk: Boolean,
    val anchorElapsedMs: Long,
    val bootCount: Int = -1,
)
