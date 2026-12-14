package com.thapp.gamebooster.infrastructure.adb_wireless

import com.thapp.gamebooster.privileged.adb.IAdbPrivilegedService

private data class ShellSession(val pending: Boolean, val id: Long)

private fun IAdbPrivilegedService.readShellSession(): ShellSession {
    val fields = rollbackStatus.associate { it.substringBefore('=') to it.substringAfter('=') }
    return ShellSession(fields["pending"] == "true", fields["session"]?.toLongOrNull() ?: -1L)
}

private fun AdbTunnelCommandTransport.bridgeWith(capability: String): IAdbPrivilegedService? =
    bridgeOrNull()?.takeIf { runCatching { it.isSupported(capability) }.getOrDefault(false) }

private fun IAdbPrivilegedService.inSession(packageName: String, write: () -> Boolean): Boolean {
    val current = readShellSession()
    val reusable = current.pending && current.id > 0
    if (current.pending && !reusable && !rollbackAll()) return false
    val id = if (reusable) current.id else beginOptimizationSession(packageName, sessionGeneration)
    if (id <= 0) return false
    val applied = write()
    if (!applied && !reusable) closeSession(id)
    return applied
}

internal fun AdbTunnelCommandTransport.setGameModeThroughBridge(packageName: String, mode: Int): Boolean =
    runCatching {
        val bridge = bridgeWith("game-mode-rollback") ?: return@runCatching false
        bridge.inSession(packageName) { bridge.setGamePerformanceMode(packageName, mode) }
    }.getOrDefault(false)

internal fun AdbTunnelCommandTransport.setAnimationScalesThroughBridge(
    packageName: String,
    scales: List<Float>,
): Boolean = runCatching {
    val bridge = bridgeWith("animation-scales-rollback") ?: return@runCatching false
    bridge.inSession(packageName) { bridge.setAnimationScales(scales[0], scales[1], scales[2]) }
}.getOrDefault(false)

internal fun AdbTunnelCommandTransport.setGameFpsThroughBridge(packageName: String, fps: Int): Boolean =
    runCatching { bridgeWith("set-game-fps")?.setGameFpsOverride(packageName, fps.toFloat()) == true }
        .getOrDefault(false)

internal fun AdbTunnelCommandTransport.setFixedPerformanceThroughBridge(packageName: String): Boolean =
    runCatching {
        val bridge = bridgeWith("fixed-performance-mode") ?: return@runCatching false
        bridge.inSession(packageName) { bridge.setFixedPerformanceMode(true) }
    }.getOrDefault(false)

internal fun AdbTunnelCommandTransport.setDisplayModeThroughBridge(
    packageName: String,
    displayId: Int,
    modeId: Int,
): Boolean = runCatching {
    val bridge = bridgeWith("preferred-display-mode") ?: return@runCatching false
    bridge.inSession(packageName) { bridge.setPreferredDisplayMode(displayId, modeId) }
}.getOrDefault(false)

internal fun AdbTunnelCommandTransport.trimThroughBridge(pressureLevel: Int): Boolean =
    runCatching { bridgeWith("trim-background")?.trimBackgroundProcesses(pressureLevel) == true }
        .getOrDefault(false)

internal fun AdbTunnelCommandTransport.hasPendingShellSession(): Boolean =
    runCatching { bridgeOrNull()?.readShellSession()?.pending == true }.getOrDefault(false)

internal fun AdbTunnelCommandTransport.finishShellSession(): Boolean = runCatching {
    val bridge = bridgeOrNull() ?: return@runCatching true
    val session = bridge.readShellSession()
    when {
        !session.pending -> true
        session.id > 0 -> bridge.rollbackSession(session.id)
        else -> bridge.rollbackAll()
    }
}.getOrDefault(false)
