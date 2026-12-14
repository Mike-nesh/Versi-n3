package com.thapp.gamebooster.infrastructure.telemetry

import android.os.SystemClock
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelCommandTransport
import com.thapp.gamebooster.infrastructure.system_apis.HardwarePropsAdapter
import com.thapp.gamebooster.privileged.command.CommandParser
import com.thapp.gamebooster.privileged.root.RootEngine
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class TemperatureReadings(val cpu: List<Float>? = null, val gpu: List<Float>? = null) {
    val incomplete: Boolean get() = cpu == null || gpu == null

    fun completedWith(other: TemperatureReadings) = TemperatureReadings(cpu ?: other.cpu, gpu ?: other.gpu)
}

@Singleton
class TemperatureSensorReader @Inject constructor(
    private val system: HardwarePropsAdapter,
    private val adbTunnel: AdbTunnelCommandTransport,
    private val root: RootEngine,
) {
    @Volatile var latest = TemperatureReadings()
        private set
    @Volatile var needsPrivilege = false
        private set
    @Volatile private var refreshedAt = 0L
    @Volatile private var rootZones: List<Pair<String, String>>? = null

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val now = SystemClock.elapsedRealtime()
        if (refreshedAt != 0L && now - refreshedAt < REFRESH_MILLIS) return@withContext
        refreshedAt = now
        val rooted = root.cachedVerifiedAuthorization()?.available == true
        var readings = TemperatureReadings(system.cpuTemperaturesCelsius(), system.gpuTemperaturesCelsius())
        if (readings.incomplete) readings = readings.completedWith(classify(readZonesDirectly()))
        if (readings.incomplete) readings = readings.completedWith(classify(readThroughBridge()))
        if (readings.incomplete && rooted) readings = readings.completedWith(classify(readThroughRoot()))
        latest = readings
        needsPrivilege = !rooted && !adbTunnel.isConnected()
    }

    private fun readZonesDirectly(): List<String> = runCatching {
        File(THERMAL_ROOT).listFiles().orEmpty()
            .filter { it.name.startsWith("thermal_zone") }
            .mapNotNull { zone ->
                runCatching {
                    val type = File(zone, "type").readText().trim()
                    "${zone.name}:$type=${File(zone, "temp").readText().trim()}"
                }.getOrNull()
            }
    }.getOrDefault(emptyList())

    private fun readThroughBridge(): List<String> =
        runCatching { adbTunnel.bridgeOrNull()?.readThermalSnapshot()?.toList() }.getOrNull().orEmpty()

    private suspend fun readThroughRoot(): List<String> {
        val zones = rootZones ?: discoverRootZones().also { if (it.isNotEmpty()) rootZones = it }
        return zones.mapNotNull { (zone, type) ->
            readRoot("cat $THERMAL_ROOT/$zone/temp")?.let { "$zone:$type=$it" }
        }
    }

    private suspend fun discoverRootZones(): List<Pair<String, String>> {
        val listing = readRoot("ls -1 $THERMAL_ROOT/") ?: return emptyList()
        return listing.lineSequence().map { it.trim() }.filter { it.startsWith("thermal_zone") }
            .toList()
            .mapNotNull { zone -> readRoot("cat $THERMAL_ROOT/$zone/type")?.let { zone to it } }
            .filter { (_, type) -> isCpuSensor(type.lowercase()) || isGpuSensor(type.lowercase()) }
            .take(MAX_ROOT_ZONES)
    }

    private suspend fun readRoot(text: String): String? {
        val command = CommandParser.parse(text) ?: return null
        val result = root.execute(command, ROOT_TIMEOUT_MILLIS)
        return result.stdout.trim().takeIf { result.isSuccess && it.isNotEmpty() }
    }

    private fun classify(lines: List<String>): TemperatureReadings {
        val sensors = lines.mapNotNull { line ->
            val celsius = line.substringAfterLast('=').trim().toFloatOrNull()?.let(::toCelsius)
                ?: return@mapNotNull null
            line.substringBeforeLast('=').lowercase() to celsius
        }
        val preferred = sensors.filter { it.first.startsWith("hal:") }
        fun pick(matches: (String) -> Boolean): List<Float>? =
            listOf(preferred, sensors).firstNotNullOfOrNull { source ->
                source.filter { matches(it.first.substringAfter(':')) }.map { it.second }.takeIf { it.isNotEmpty() }
            }
        return TemperatureReadings(pick(::isCpuSensor), pick(::isGpuSensor))
    }

    private fun toCelsius(raw: Float): Float? {
        val celsius = when {
            raw > MILLI_THRESHOLD -> raw / MILLI
            raw > DECI_THRESHOLD -> raw / DECI
            else -> raw
        }
        return celsius.takeIf { it in MIN_CELSIUS..MAX_CELSIUS }
    }

    private fun isCpuSensor(name: String): Boolean =
        !isThresholdNode(name) && !isGpuSensor(name) &&
            (name.contains("cpu") || name in setOf("big", "mid", "little") || name.startsWith("apc"))

    private fun isGpuSensor(name: String): Boolean =
        !isThresholdNode(name) && listOf("gpu", "mali", "g3d", "kgsl").any { name.contains(it) }

    private fun isThresholdNode(name: String): Boolean =
        listOf("step", "trip", "limit", "lowf", "lmh", "cooling").any { name.contains(it) }

    private companion object {
        const val THERMAL_ROOT = "/sys/class/thermal"
        const val REFRESH_MILLIS = 3_000L
        const val ROOT_TIMEOUT_MILLIS = 2_500L
        const val MAX_ROOT_ZONES = 12
        const val MILLI_THRESHOLD = 1_000f
        const val MILLI = 1_000f
        const val DECI_THRESHOLD = 200f
        const val DECI = 10f
        const val MIN_CELSIUS = 1f
        const val MAX_CELSIUS = 150f
    }
}
