package com.thapp.gamebooster.monitor

import com.thapp.gamebooster.domain.models.compat.AuthorizationMode

internal data class GameSurfaceReading(
    val pkg: String,
    val startedAt: Long,
    val mode: AuthorizationMode,
    val elapsed: Long,
    val revision: Long,
    val frames: FrameRateSnapshot,
)
