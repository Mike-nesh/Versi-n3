package com.thapp.gamebooster.infrastructure.compat.detector

import com.thapp.gamebooster.domain.models.compat.HardwareTopology
import com.thapp.gamebooster.domain.models.compat.PlatformCapabilities

data class PlatformInspection(
    val capabilities: PlatformCapabilities,
    val topology: HardwareTopology?,
)
