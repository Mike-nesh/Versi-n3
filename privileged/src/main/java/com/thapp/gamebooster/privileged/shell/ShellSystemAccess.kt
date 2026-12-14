package com.thapp.gamebooster.privileged.shell

import com.thapp.gamebooster.core.command.TuningSpec
import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.IBinder
import java.io.File

internal object ShellSystemAccess {
    private val packageNamePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    fun validPackage(name: String?): Boolean = name != null && packageNamePattern.matches(name)

    fun firstLine(path: String, max: Int = 128): String? = try {
        File(path).inputStream().use { input ->
            val data = ByteArray(max)
            val count = input.read(data)
            if (count <= 0) null else String(data, 0, count, Charsets.UTF_8)
                .lineSequence().firstOrNull()?.trim()?.take(max)
        }
    } catch (_: Exception) { null }

    fun hardware(): Array<String> = arrayOf(
        "api=" + android.os.Build.VERSION.SDK_INT,
        "abi=" + (android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"),
        "cpuCount=" + Runtime.getRuntime().availableProcessors(),
        "memTotal=" + (firstLine("/proc/meminfo") ?: "unavailable"),
    )

    fun cpu(policy: String?): Array<String> {
        if (policy == null ||
            !policy.matches(Regex("/sys/devices/system/cpu/cpufreq/policy[0-9]{1,4}")))
            return arrayOf("error=invalid-policy")
        return (listOf("scaling_governor", "scaling_cur_freq", "scaling_min_freq",
            "scaling_max_freq", "cpuinfo_min_freq", "cpuinfo_max_freq").map {
            it + "=" + (firstLine(policy + "/" + it) ?: "unavailable")
        }).toTypedArray()
    }

    fun gpu(): Array<String> {
        val roots = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/max_gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq",
            "/sys/kernel/gpu/gpu_clock",
        )
        return roots.map { it + "=" + (firstLine(it) ?: "unavailable") }.toTypedArray()
    }

    fun thermal(): Array<String> {
        val all = File("/sys/class/thermal").listFiles()?.asSequence()
            ?.filter { it.name.matches(Regex("thermal_zone[0-9]{1,3}")) }
            ?.sortedBy { it.name }?.take(128)?.toList() ?: emptyList()
        return (halTemperatures() + all.mapNotNull { zone ->
            val temp = firstLine(File(zone, "temp").path, 32)
            if (temp == null) null
            else zone.name + ":" + (firstLine(File(zone, "type").path, 64) ?: "unknown") +
                "=" + temp
        }).toTypedArray()
    }

    private fun halTemperatures(): List<String> {
        val dump = readShellCommand(listOf("dumpsys", "thermalservice"), 65_536) ?: return emptyList()
        val section = dump.substringAfter("Current temperatures from HAL:", dump)
            .substringBefore("Current cooling devices")
        return Regex("mValue=(-?[0-9.]+), mType=([01]),").findAll(section).map {
            val kind = if (it.groupValues[2] == "0") "cpu" else "gpu"
            "hal:$kind=${it.groupValues[1]}"
        }.take(32).toList()
    }

    fun battery(): Array<String> {
        val root = "/sys/class/power_supply/battery/"
        return listOf("capacity", "temp", "voltage_now", "current_now", "status", "health")
            .map { it + "=" + (firstLine(root + it) ?: "unavailable") }.toTypedArray()
    }

    fun display(displayId: Int): Array<String> {
        if (displayId !in 0..16) return arrayOf("error=invalid-display")
        val manager = systemContext()?.getSystemService(Context.DISPLAY_SERVICE)
            as? DisplayManager ?: return arrayOf("error=no-display-service")
        val d = manager.getDisplay(displayId) ?: return arrayOf("error=no-display")
        return d.supportedModes.map {
            "mode=" + it.modeId + ";width=" + it.physicalWidth +
                ";height=" + it.physicalHeight + ";hz=" + it.refreshRate
        }.toTypedArray()
    }

    fun process(packageName: String?): Array<String> {
        if (!validPackage(packageName)) return arrayOf("error=invalid-package")
        val context = systemContext() ?: return arrayOf("error=no-context")
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE)
            as? ActivityManager ?: return arrayOf("error=no-activity-manager")
        return manager.runningAppProcesses.orEmpty().asSequence()
            .filter { packageName in it.pkgList.orEmpty() }.take(16).map {
                "pid=" + it.pid + ";importance=" + it.importance + ";name=" + it.processName
            }.toList().toTypedArray()
    }

    fun window(): Any? = binderInterface("window", "android.view.IWindowManager\$Stub")

    fun game(): Any? = if (android.os.Build.VERSION.SDK_INT >= 31)
        binderInterface("game", "android.app.IGameManagerService\$Stub") else null

    private fun binderInterface(name: String, stubClass: String): Any? = try {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, name) as? IBinder ?: return null
        Class.forName(stubClass)
            .getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    } catch (_: Throwable) { null }

    fun scales(): FloatArray? = try {
        val interfaceWindow = window() ?: return null
        val method = interfaceWindow.javaClass.getMethod(
            "getAnimationScale", Int::class.javaPrimitiveType)
        FloatArray(3) { index -> method.invoke(interfaceWindow, index) as Float }
    } catch (_: Throwable) { null }

    fun setScales(values: FloatArray): Boolean = try {
        if (values.size != 3 || values.any { !it.isFinite() || it !in 0f..10f })
            return false
        val interfaceWindow = window() ?: return false
        val method = interfaceWindow.javaClass.getMethod("setAnimationScale",
            Int::class.javaPrimitiveType, Float::class.javaPrimitiveType)
        for (i in 0..2) method.invoke(interfaceWindow, i, values[i])
        val actual = scales() ?: return false
        actual.indices.all { kotlin.math.abs(actual[it] - values[it]) <= 0.002f }
    } catch (_: Throwable) { false }

    private fun userId(): Int = android.os.Process.myUid() / 100_000

    fun readGameMode(packageName: String): Int? = try {
        val service = game() ?: return null
        service.javaClass.getMethod("getGameMode", String::class.java, Int::class.javaPrimitiveType)
            .invoke(service, packageName, userId()) as? Int
    } catch (_: Throwable) { null }

    fun setGameMode(packageName: String, mode: Int): Boolean = try {
        val service = game() ?: return false
        service.javaClass.getMethod(
            "setGameMode", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        ).invoke(service, packageName, mode, userId())
        readGameMode(packageName) == mode
    } catch (_: Throwable) { false }

    fun setGameFpsOverride(packageName: String?, fps: Float): Boolean {
        if (!validPackage(packageName) || !fps.isFinite() || fps !in 24f..240f) return false
        val pkg = packageName ?: return false
        if (android.os.Build.VERSION.SDK_INT < 31) return false
        val previous = readShellCommand(listOf("device_config", "get", "game_overlay", pkg)) ?: return false
        val merged = runCatching { TuningSpec.mergeOverlay(previous, 2, null, kotlin.math.round(fps).toInt()) }
            .getOrNull() ?: return false
        return runShellCommand(listOf("device_config", "put", "game_overlay", pkg, merged))
    }

    fun setFixedPerformanceMode(enabled: Boolean): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 30) return false
        val value = if (enabled) "true" else "false"
        return runShellCommand(listOf("cmd", "power", "set-fixed-performance-mode-enabled", value))
    }

    fun setPreferredDisplayMode(displayId: Int, modeId: Int): Boolean {
        if (displayId !in 0..16 || modeId <= 0 || android.os.Build.VERSION.SDK_INT < 33) return false
        val manager = systemContext()?.getSystemService(Context.DISPLAY_SERVICE)
            as? DisplayManager ?: return false
        val mode = manager.getDisplay(displayId)?.supportedModes
            ?.firstOrNull { it.modeId == modeId } ?: return false
        return applyDisplayMode(
            displayId, "${mode.physicalWidth} ${mode.physicalHeight} ${mode.refreshRate}",
        )
    }

    fun readPreferredDisplayMode(displayId: Int): String? {
        if (displayId !in 0..16 || android.os.Build.VERSION.SDK_INT < 33) return null
        val output = readShellCommand(
            listOf("cmd", "display", "get-user-preferred-display-mode", displayId.toString()),
        ) ?: return null
        val value = output.substringAfter("User preferred display mode:", "").trim()
        if (value == "null") return NO_DISPLAY_MODE
        val parts = value.split(' ')
        return value.takeIf { parts.size == 3 && parts.all { it.toFloatOrNull() != null } }
    }

    fun applyDisplayMode(displayId: Int, value: String): Boolean {
        val command = if (value == NO_DISPLAY_MODE) {
            listOf("cmd", "display", "clear-user-preferred-display-mode")
        } else {
            listOf("cmd", "display", "set-user-preferred-display-mode") + value.split(' ')
        }
        return runShellCommand(command + displayId.toString())
    }

    private const val NO_DISPLAY_MODE = "none"

    fun trimBackgroundProcesses(pressureLevel: Int): Boolean {
        if (pressureLevel !in 5..80) return false
        val caches = runShellCommand(listOf("pm", "trim-caches", "256M"))
        val killed = if (pressureLevel >= 40) runShellCommand(listOf("am", "kill-all")) else true
        return caches && killed
    }

    private fun runShellCommand(args: List<String>, timeoutMillis: Long = 3_000L): Boolean {
        val process = try {
            ProcessBuilder(args).redirectErrorStream(true).start()
        } catch (_: Exception) {
            return false
        }
        return try {
            val done = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                process.waitFor(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
            } else {
                val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMillis
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    try {
                        process.exitValue()
                        break
                    } catch (_: IllegalThreadStateException) {
                        Thread.sleep(20L)
                    }
                }
                runCatching { process.exitValue(); true }.getOrDefault(false)
            }
            if (!done) false else process.exitValue() == 0
        } catch (_: Exception) {
            false
        } finally {
            runCatching { process.destroy() }
        }
    }

    private fun readShellCommand(args: List<String>, limit: Int = 4096): String? {
        val process = runCatching { ProcessBuilder(args).start() }.getOrNull() ?: return null
        return try {
            val output = process.inputStream.bufferedReader().use { it.readText().take(limit).trim() }
            output.takeIf { process.waitFor() == 0 }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { process.destroy() }
        }
    }

    private fun systemContext(): Context? = ShellSystemContextProvider.getSystemContext()
}
