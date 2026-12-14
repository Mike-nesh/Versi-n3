package com.thapp.gamebooster.privileged.shell

import android.os.Binder
import android.os.Process
import android.system.Os
import com.thapp.gamebooster.infrastructure.root.RootCatalogWhitelist
import com.thapp.gamebooster.privileged.adb.IAdbPrivilegedService
import com.thapp.gamebooster.privileged.command.CommandWire
import com.thapp.gamebooster.privileged.ipc.CommandDiagnostic
import com.thapp.gamebooster.privileged.ipc.CommandRuntime
import java.io.File
import java.io.FileOutputStream
import java.util.Properties
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

internal class AdbShellBinder(
    private val allowedAppUid: Int,
    private val generation: Long,
) : IAdbPrivilegedService.Stub() {
    private val directory = File("/data/local/tmp/gamebooster_adb_" + allowedAppUid)
    private val journal = File(directory, "shell_rollback_v1.properties")
    private val nextId = AtomicLong(System.currentTimeMillis().coerceAtLeast(1))
    private var activeSession: Long = -1
    private var activeGame: String? = null
    private var lastError: String = "none"

    init {
        require(Process.myUid() == 2000 && allowedAppUid in 10000..199999)
        check(directory.isDirectory || directory.mkdirs())
        Os.chmod(directory.absolutePath, 448)
        if (journal.exists()) restoreJournal()
    }

    private fun authorize() {
        val caller = Binder.getCallingUid()
        if (caller != allowedAppUid && caller != 2000)
            throw SecurityException("Gamebooster Binder UID denied")
    }

    override fun getProtocolVersion(): Int { authorize(); return 2 }
    override fun getServerUid(): Int { authorize(); return Process.myUid() }
    override fun getSessionGeneration(): Long { authorize(); return generation }
    override fun ping(expectedGeneration: Long): Boolean {
        authorize()
        return expectedGeneration == generation && Process.myUid() == 2000
    }

    override fun getCapabilities(): Array<String> {
        authorize()
        val list = mutableListOf("shell-binder-v1", "typed-exec-v1",
            "read-cpu", "read-gpu", "read-battery", "read-thermal",
            "read-display", "read-process", "trim-background")
        if (android.os.Build.VERSION.SDK_INT >= 33) list += "preferred-display-mode"
        if (android.os.Build.VERSION.SDK_INT >= 30) list += "fixed-performance-mode"
        if (ShellSystemAccess.scales() != null) list += "animation-scales-rollback"
        if (android.os.Build.VERSION.SDK_INT >= 31) list += "set-game-fps"
        if (ShellSystemAccess.game() != null) list += "read-game-mode"
        if (ShellSystemAccess.readGameMode("com.android.settings") != null)
            list += "game-mode-rollback"
        return list.toTypedArray()
    }

    override fun isSupported(capability: String?): Boolean {
        authorize()
        return capability != null && capability in getCapabilities()
    }

    override fun readHardwareSnapshot(): Array<String> {
        authorize(); return ShellSystemAccess.hardware()
    }
    override fun readCpuPolicy(policyPath: String?): Array<String> {
        authorize(); return ShellSystemAccess.cpu(policyPath)
    }
    override fun readGpuFrequencies(): Array<String> {
        authorize(); return ShellSystemAccess.gpu()
    }
    override fun readThermalSnapshot(): Array<String> {
        authorize(); return ShellSystemAccess.thermal()
    }
    override fun readBatterySnapshot(): Array<String> {
        authorize(); return ShellSystemAccess.battery()
    }
    override fun readDisplayModes(displayId: Int): Array<String> {
        authorize()
        return runCatching { ShellSystemAccess.display(displayId) }
            .getOrDefault(arrayOf("error=display-unavailable"))
    }
    override fun readProcessState(packageName: String?): Array<String> {
        authorize()
        return runCatching { ShellSystemAccess.process(packageName) }
            .getOrDefault(arrayOf("error=process-unavailable"))
    }

    override fun executeTyped(
        commandWire: ByteArray,
        timeoutMillis: Long,
        expectedGeneration: Long,
    ): ByteArray {
        authorize()
        if (Process.myUid() != 2000) return typedFailure("shell-uid-required")
        if (expectedGeneration != generation) return typedFailure("stale-generation")
        if (timeoutMillis !in 1L..30_000L) return typedFailure("invalid-timeout")
        if (commandWire.isEmpty()) return typedFailure("empty-command")
        return try {
            val decoded = CommandWire.decode(commandWire)
            if (decoded.requiresRoot) return typedFailure("root-only-command")
            val allowed = if (decoded.isMutation) {
                RootCatalogWhitelist.canMutate(decoded)
            } else {
                RootCatalogWhitelist.canRead(decoded)
            }
            if (!allowed) return typedFailure("operation-not-allowed")
            val result = runBlocking {
                withTimeoutOrNull(timeoutMillis) {
                    CommandRuntime.execute(decoded, timeoutMillis)
                }
            }
            if (result == null) {
                CommandWire.encodeResult(CommandWire.Result(-1, "", "timeout", true))
            } else {
                CommandWire.encodeResult(
                    CommandWire.Result(result.exitCode, result.stdout, result.stderr, false),
                )
            }
        } catch (error: CommandDiagnostic) {
            typedFailure("diagnostic-" + error.resourceId)
        } catch (error: Exception) {
            typedFailure(
                error.javaClass.simpleName + ": " + (error.message ?: "unknown").take(512),
            )
        }
    }

    private fun typedFailure(reason: String): ByteArray =
        CommandWire.encodeResult(CommandWire.Result(-1, "", reason, false))

    override fun setGameFpsOverride(packageName: String?, fps: Float): Boolean {
        authorize()
        return ShellSystemAccess.setGameFpsOverride(packageName, fps)
    }

    @Synchronized
    override fun setFixedPerformanceMode(enabled: Boolean): Boolean {
        authorize()
        if (!enabled) return ShellSystemAccess.setFixedPerformanceMode(false)
        if (activeSession <= 0) return false
        val props = load() ?: return false
        props.setProperty("fixedPerformance", "1")
        return persist(props) && ShellSystemAccess.setFixedPerformanceMode(true)
    }

    @Synchronized
    override fun setPreferredDisplayMode(displayId: Int, modeId: Int): Boolean {
        authorize()
        if (activeSession <= 0) return false
        val props = load() ?: return false
        if (!props.containsKey("displayBefore")) {
            val before = ShellSystemAccess.readPreferredDisplayMode(displayId) ?: return false
            props.setProperty("displayBefore", before)
            props.setProperty("displayId", displayId.toString())
            if (!persist(props)) return false
        }
        return ShellSystemAccess.setPreferredDisplayMode(displayId, modeId)
    }

    override fun trimBackgroundProcesses(pressureLevel: Int): Boolean {
        authorize()
        return ShellSystemAccess.trimBackgroundProcesses(pressureLevel)
    }

    @Synchronized
    override fun beginOptimizationSession(
        packageName: String?, expectedGeneration: Long,
    ): Long {
        authorize()
        if (expectedGeneration != generation || !ShellSystemAccess.validPackage(packageName) ||
            activeSession > 0 || journal.exists() || packageName == null) return -1
        val scales = ShellSystemAccess.scales() ?: return -1
        val sessionId = nextId.incrementAndGet()
        val properties = Properties().apply {
            setProperty("version", "1")
            setProperty("generation", generation.toString())
            setProperty("session", sessionId.toString())
            setProperty("game", packageName)
            for (i in 0..2) setProperty("animation" + i, scales[i].toString())
        }
        if (!persist(properties)) return -1
        activeSession = sessionId
        activeGame = packageName
        return sessionId
    }

    @Synchronized
    override fun setAnimationScales(window: Float, transition: Float, animator: Float): Boolean {
        authorize()
        if (activeSession <= 0 || !journal.exists()) return false
        val requested = floatArrayOf(window, transition, animator)
        if (requested.any { !it.isFinite() || it !in 0f..1f }) return false
        val props = load() ?: return false
        requested.forEachIndexed { index, value -> props.setProperty("animationApplied$index", value.toString()) }
        if (!persist(props)) return false
        if (ShellSystemAccess.setScales(requested)) return true
        lastError = "animation-write-or-readback-failed"
        return false
    }

    @Synchronized
    override fun setGamePerformanceMode(packageName: String?, mode: Int): Boolean {
        authorize()
        if (activeSession <= 0 || packageName == null || !ShellSystemAccess.validPackage(packageName) ||
            mode !in 1..4 || android.os.Build.VERSION.SDK_INT < 31) return false
        val current = ShellSystemAccess.readGameMode(packageName) ?: return false
        val props = load() ?: return false
        if (props.containsKey("gameModeBefore") && props.getProperty("game") != packageName) return false
        props.setProperty("game", packageName)
        if (!props.containsKey("gameModeBefore")) {
            props.setProperty("gameModeBefore", current.toString())
        }
        props.setProperty("gameModeApplied", mode.toString())
        if (!persist(props)) return false
        if (ShellSystemAccess.setGameMode(packageName, mode)) return true
        lastError = "game-mode-write-or-readback-failed"
        return false
    }

    @Synchronized
    override fun rollbackSession(sessionId: Long): Boolean {
        authorize()
        return sessionId > 0 && sessionId == activeSession && restoreJournal()
    }

    @Synchronized
    override fun rollbackAll(): Boolean { authorize(); return restoreJournal() }

    @Synchronized
    override fun getRollbackStatus(): Array<String> {
        authorize()
        return arrayOf("pending=" + journal.exists(), "session=" + activeSession,
            "generation=" + generation, "lastError=" + lastError)
    }

    @Synchronized
    override fun closeSession(sessionId: Long) {
        authorize()
        if (sessionId == activeSession) restoreJournal()
    }

    @Synchronized
    override fun shutdownServer(expectedGeneration: Long): Boolean {
        authorize()
        if (expectedGeneration != generation || !restoreJournal()) return false

        Thread({
            try { Thread.sleep(120) } catch (_: InterruptedException) { }
            kotlin.system.exitProcess(0)
        }, "gb-shell-clean-shutdown").start()
        return true
    }

    private fun load(): Properties? = try {
        if (!journal.isFile) null
        else Properties().apply { journal.inputStream().use { load(it) } }
    } catch (_: Exception) { null }

    private fun persist(p: Properties): Boolean = try {
        val staging = File(directory, "shell_rollback_v1.pending")
        FileOutputStream(staging).use {
            p.store(it, "Gamebooster reversible shell settings")
            it.fd.sync()
        }
        Os.chmod(staging.absolutePath, 384)
        Os.rename(staging.absolutePath, journal.absolutePath)
        true
    } catch (error: Exception) {
        lastError = "journal-write-" + error.javaClass.simpleName
        false
    }

    @Synchronized
    private fun restoreJournal(): Boolean {
        if (!journal.exists()) {
            activeSession = -1
            activeGame = null
            return true
        }
        val props = load() ?: return false
        if (props.getProperty("version") != "1") return false
        return try {
            if (!restoreScales(props) || !restoreGameMode(props)) return false
            if (props.getProperty("fixedPerformance") != null &&
                !ShellSystemAccess.setFixedPerformanceMode(false)
            ) return false
            val display = props.getProperty("displayBefore")
            if (display != null && !ShellSystemAccess.applyDisplayMode(
                    props.getProperty("displayId").toInt(), display,
                )
            ) return false
            if (!journal.delete()) return false
            activeSession = -1
            activeGame = null
            lastError = "none"
            true
        } catch (error: Exception) {
            lastError = "rollback-" + error.javaClass.simpleName
            false
        }
    }

    private fun restoreScales(props: Properties): Boolean {
        val current = ShellSystemAccess.scales() ?: return false
        val target = FloatArray(3) { index ->
            val before = props.getProperty("animation" + index).toFloat()
            require(before.isFinite() && before in 0f..10f)
            val applied = props.getProperty("animationApplied$index")?.toFloatOrNull()
            if (applied != null && kotlin.math.abs(current[index] - applied) <= 0.002f) before else current[index]
        }
        return target.contentEquals(current) || ShellSystemAccess.setScales(target)
    }

    private fun restoreGameMode(props: Properties): Boolean {
        val applied = props.getProperty("gameModeApplied")?.toIntOrNull() ?: return true
        val before = props.getProperty("gameModeBefore")?.toIntOrNull() ?: return true
        val game = props.getProperty("game") ?: return false
        if (ShellSystemAccess.readGameMode(game) != applied) return true
        return ShellSystemAccess.setGameMode(game, before)
    }
}
