package com.thapp.gamebooster.privileged.command

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

object HardwareInventoryReader {
    val candidates = listOf(
        "/sys/fs/cgroup/cgroup.freeze", "/sys/fs/cgroup/uid_0/cgroup.freeze", "/dev/freezer/cgroup.freeze", "/dev/freezer/freezer.state",
        "/sys/class/power_supply/battery/bypass_charging", "/sys/class/power_supply/battery/bypass",
        "/sys/class/power_supply/battery/input_suspend", "/sys/class/power_supply/battery/charging_enabled",
        "/sys/class/power_supply/battery/constant_charge_current_max",
        "/sys/class/power_supply/usb/charge_disable",
    )
    private val cpuLeaves = listOf("related_cpus", "cpuinfo_min_freq", "cpuinfo_max_freq", "scaling_cur_freq",
        "scaling_available_frequencies", "scaling_governor", "scaling_available_governors")
    private val gpuLeaves = listOf("cur_freq", "min_freq", "max_freq", "available_frequencies", "governor", "available_governors")

    fun capture(): String {
        val root = JSONObject()
        root.put("uid", android.os.Process.myUid())
        val reads = JSONObject()
        val children = JSONObject()
        val presence = JSONObject()
        val writable = JSONObject()
        fun node(path: String) {
            val file = File(path)
            val status = try {
                if (file.exists()) "PRESENT" else "ABSENT"
            } catch (_: Exception) { "UNKNOWN" }
            presence.put(path, status)
            reads.put(path, read(file) ?: JSONObject.NULL)
            writable.put(path, if (status == "PRESENT") file.canWrite() else JSONObject.NULL)
        }
        fun directory(path: String, pattern: Regex, leaves: List<String>) {
            val names = try { File(path).list()?.filter { pattern.matches(it) }?.sorted()?.takeIf { it.size <= 64 } }
                catch (_: Exception) { null }
            children.put(path, names?.let(::JSONArray) ?: JSONObject.NULL)
            names.orEmpty().forEach { name -> leaves.forEach { leaf -> node("$path/$name/$leaf") } }
        }
        node("/sys/devices/system/cpu/present")
        node("/sys/devices/system/cpu/online")
        directory("/sys/devices/system/cpu/cpufreq", Regex("policy[0-9]+"), cpuLeaves)
        directory("/sys/class/devfreq", Regex("[A-Za-z0-9_.:+,-]+"), gpuLeaves)
        listOf("/sys/class/kgsl", "/sys/class/devfreq", "/sys/kernel/gpu").forEach(::node)
        listOf("/sys/class/kgsl/kgsl-3d0/devfreq", "/sys/kernel/gpu").forEach { path ->
            gpuLeaves.forEach { node("$path/$it") }
        }
        candidates.forEach(::node)
        root.put("reads", reads).put("children", children).put("presence", presence).put("writable", writable)
        return root.toString().also { require(it.toByteArray().size <= 65_536) }
    }

    private fun read(file: File): String? = try {
        val canonical = file.canonicalPath
        if (!listOf("/sys/", "/dev/freezer/").any(canonical::startsWith) || !file.isFile) null
        else file.inputStream().use { stream ->
            val bytes = ByteArray(4097)
            var size = 0
            while (size < bytes.size) {
                val count = stream.read(bytes, size, bytes.size - size)
                if (count < 0) break
                size += count
            }
            if (size > 4096) null else String(bytes, 0, size, Charsets.UTF_8).trim()
        }
    } catch (_: Exception) { null }
}
