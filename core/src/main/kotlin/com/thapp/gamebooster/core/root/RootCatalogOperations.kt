package com.thapp.gamebooster.core.root

class RootCatalogOperations(
    private val driver: RootNodeDriver,
    private val executor: RootNineStepExecutor,
) {
    suspend fun discoverCpuClusters(): List<String> {
        val policies = driver.listDirectories("/sys/devices/system/cpu/cpufreq", "policy")
        if (policies.isNotEmpty()) return policies
        val fallback = "/sys/devices/system/cpu/cpu0/cpufreq"
        return if (driver.exists("$fallback/scaling_governor")) listOf(fallback) else emptyList()
    }

    suspend fun discoverGpuBase(forFrequency: Boolean = false): Pair<String, Boolean>? {
        val attributes = if (forFrequency) listOf("min_freq", "max_freq", "available_frequencies")
            else listOf("governor", "available_governors")
        suspend fun usable(base: String) = attributes.all { driver.read("$base/$it")?.isNotBlank() == true }
        val kgsl = "/sys/class/kgsl/kgsl-3d0/devfreq"
        if (usable(kgsl)) return kgsl to false
        val devfreq = driver.listDirectories("/sys/class/devfreq", "").firstOrNull { base ->
            (base.contains("gpu") || base.contains("mali") || base.contains("kgsl")) && usable(base)
        }
        return devfreq?.let { it to false }
    }

    suspend fun r1CpuGovernor(requestedGovernor: String): NineStepResult {
        val clusters = discoverCpuClusters()
        if (clusters.isEmpty()) return executor.executeTransaction("R1", "cpufreq", emptyList())
        val requests = mutableListOf<NodeMutationRequest>()
        for (cluster in clusters) {
            val avail = driver.read("$cluster/scaling_available_governors")?.trim()?.split(Regex("\\s+"))?.filter { it.isNotBlank() }?.toSet()
            if (avail.isNullOrEmpty()) return executor.executeTransaction("R1", "cpufreq", emptyList())
            requests += NodeMutationRequest("$cluster/scaling_governor", requestedGovernor, avail)
        }
        return executor.executeTransaction("R1 Governor CPU", "scaling_governor (${clusters.size} clusters)", requests)
    }

    suspend fun r2CpuFrequencyLimits(preset: String): NineStepResult {
        val clusters = discoverCpuClusters()
        if (clusters.isEmpty()) return executor.executeTransaction("R2", "cpufreq", emptyList())
        val ratio = when (preset.lowercase()) {
            "competitivo", "100" -> 1.0
            "ahorro", "70" -> 0.70
            else -> 0.85
        }
        val requests = mutableListOf<NodeMutationRequest>()
        for (cluster in clusters) {
            val rawFreqs = driver.read("$cluster/scaling_available_frequencies")?.trim()
            val minCur = driver.read("$cluster/scaling_min_freq")?.trim()?.toLongOrNull() ?: return executor.executeTransaction("R2", "unreadable CPU minimum", emptyList())
            val steps = rawFreqs?.split(Regex("\\s+"))?.mapNotNull { it.toLongOrNull() }?.filter { it > 0L }?.sorted().orEmpty()
            if (steps.isEmpty()) return executor.executeTransaction("R2", "cpufreq", emptyList())
            val maxStep = steps.last()
            val target = steps.filter { it >= minCur && it <= (maxStep * ratio).toLong() }.maxOrNull() ?: return executor.executeTransaction("R2", "no compatible CPU frequency", emptyList())
            requests += NodeMutationRequest("$cluster/scaling_max_freq", target.toString(), steps.map { it.toString() }.toSet())
        }
        return executor.executeTransaction("R2 CPU Freq Limits", "scaling_max_freq (${clusters.size} clusters)", requests)
    }

    suspend fun r2CpuMinFrequency(minPercent: Int = 60): NineStepResult {
        val clusters = discoverCpuClusters()
        if (clusters.isEmpty()) return executor.executeTransaction("R2 Min", "cpufreq", emptyList())
        val ratio = minPercent.coerceIn(10, 90) / 100.0
        val requests = mutableListOf<NodeMutationRequest>()
        for (cluster in clusters) {
            val rawFreqs = driver.read("$cluster/scaling_available_frequencies")?.trim()
            val maxCur = driver.read("$cluster/scaling_max_freq")?.trim()?.toLongOrNull() ?: continue
            val steps = rawFreqs?.split(Regex("\\s+"))?.mapNotNull { it.toLongOrNull() }?.filter { it in 1L..maxCur }?.sorted().orEmpty()
            if (steps.isEmpty()) continue
            val target = steps.firstOrNull { it >= (steps.last() * ratio).toLong() } ?: steps.last()
            requests += NodeMutationRequest("$cluster/scaling_min_freq", target.toString(), steps.map { it.toString() }.toSet())
        }
        return executor.executeTransaction("R2 CPU Min Floor", "scaling_min_freq (${requests.size} clusters)", requests)
    }

    suspend fun r3GamePriority(uclampPercent: String = "60.00"): NineStepResult {
        val uclampNode = "/dev/cpuctl/top-app/cpu.uclamp.min"
        if (!driver.exists(uclampNode)) return executor.executeTransaction("R3", "uclamp", emptyList())
        val maxRaw = driver.read("/dev/cpuctl/top-app/cpu.uclamp.max")?.trim()
        val reqVal = uclampPercent.toDoubleOrNull() ?: return executor.executeTransaction("R3", "invalid uclamp value", emptyList())
        val maxAllowed = if (maxRaw == null || maxRaw == "max") 100.0 else (maxRaw.toDoubleOrNull() ?: 100.0)
        val req = NodeMutationRequest(uclampNode, uclampPercent) { reqVal in 0.0..maxAllowed }
        return executor.executeTransaction("R3 Game Priority", "top-app uclamp", listOf(req))
    }

    suspend fun r4GpuGovernor(requestedGovernor: String): NineStepResult {
        val (base, isMaliKernel) = discoverGpuBase() ?: return executor.executeTransaction("R4", "gpu", emptyList())
        val availNode = if (isMaliKernel) "$base/gpu_available_governor" else "$base/available_governors"
        val govNode = if (isMaliKernel) "$base/gpu_governor" else "$base/governor"
        val avail = driver.read(availNode)?.trim()?.split(Regex("\\s+"))?.filter { it.isNotBlank() }?.toSet()
        if (avail.isNullOrEmpty()) return executor.executeTransaction("R4", "gpu", emptyList())
        return executor.executeTransaction("R4 Governor GPU", govNode, listOf(NodeMutationRequest(govNode, requestedGovernor, avail)))
    }

    suspend fun r5GpuMinFrequency(level: String = "medium"): NineStepResult {
        val (base, isMaliKernel) = discoverGpuBase(forFrequency = true) ?: return executor.executeTransaction("R5", "gpu", emptyList())
        val freqListNode = if (isMaliKernel) "$base/gpu_freq_table" else "$base/available_frequencies"
        val minNode = if (isMaliKernel) "$base/gpu_min_clock" else "$base/min_freq"
        val maxNode = if (isMaliKernel) "$base/gpu_max_clock" else "$base/max_freq"
        val maxAllowed = driver.read(maxNode)?.trim()?.toLongOrNull() ?: return executor.executeTransaction("R5", "unreadable GPU maximum", emptyList())
        val steps = driver.read(freqListNode)?.trim()?.split(Regex("\\s+"))?.mapNotNull { it.toLongOrNull() }?.filter { it in 1L..maxAllowed }?.sorted().orEmpty()
        if (steps.isEmpty()) return executor.executeTransaction("R5", "gpu", emptyList())
        val chosen = when (level.lowercase()) {
            "low" -> steps.first()
            "medium" -> steps[steps.size / 2]
            else -> level.toLongOrNull()?.takeIf { it in steps } ?: steps[steps.size / 2]
        }
        return executor.executeTransaction("R5 GPU Min Freq", minNode, listOf(NodeMutationRequest(minNode, chosen.toString(), steps.map { it.toString() }.toSet())))
    }

    suspend fun r6AdrenoAdvanced(attribute: String? = null): NineStepResult {
        val base = "/sys/class/kgsl/kgsl-3d0"
        val attributes = listOf("force_rail_on", "force_no_nap", "bus_split")
        val nodes = attributes.filter { attribute == null || it == attribute }.map { "$base/$it" }
        if (nodes.any { !driver.exists(it) }) return executor.executeTransaction("R6", "kgsl", emptyList())
        val requests = nodes.map { NodeMutationRequest(it, "1", setOf("0", "1")) }
        return executor.executeTransaction("R6 Adreno Advanced", attribute ?: "kgsl rails+no_nap+bus_split", requests)
    }

    suspend fun r7ProtectGameFromOom(packageName: String, scoreAdj: String = "-300"): NineStepResult {
        val pid = driver.pidOf(packageName) ?: return executor.executeTransaction("R7", "oom_score_adj", emptyList())
        val statPath = "/proc/$pid/stat"
        val oomPath = "/proc/$pid/oom_score_adj"
        val startBefore = startTimeToken(driver.read(statPath)) ?: return executor.executeTransaction("R7", "oom_score_adj", emptyList())
        val req = NodeMutationRequest("$oomPath:$startBefore", scoreAdj) { it.toIntOrNull() in -900..1000 }
        return executor.executeTransaction("R7 OOM Protection", oomPath, listOf(req)) {
            startTimeToken(driver.read(statPath)) == startBefore
        }
    }

    suspend fun r8ChargingCurrentLimit(requestedMicroAmps: String = "1500000"): NineStepResult {
        val node = "/sys/class/power_supply/battery/constant_charge_current"
        if (!driver.isCharging() || !driver.exists(node)) return executor.executeTransaction("R8", node, emptyList())
        val currentLimit = driver.read(node)?.trim()?.toLongOrNull() ?: return executor.executeTransaction("R8", node, emptyList())
        val reqLong = requestedMicroAmps.toLongOrNull() ?: return executor.executeTransaction("R8", "invalid charging current", emptyList())
        val safeTarget = minOf(currentLimit, reqLong).toString()
        val req = NodeMutationRequest(node, safeTarget) { (it.toLongOrNull() ?: -1L) in 250_000L..currentLimit }
        return executor.executeTransaction("R8 Charging Limit", node, listOf(req))
    }

    suspend fun r9BypassCharging(): NineStepResult {
        val verifiedNode = VERIFIED_BYPASS_NODES[driver.deviceCodeName() to driver.deviceModel()]
            ?: return executor.executeTransaction("R9", "bypass", emptyList())
        if (!driver.isCharging() || !driver.exists(verifiedNode.first)) {
            return executor.executeTransaction("R9", verifiedNode.first, emptyList())
        }
        val req = NodeMutationRequest(verifiedNode.first, verifiedNode.second, setOf("0", "1"))
        return executor.executeTransaction("R9 Battery charging switch", verifiedNode.first, listOf(req))
    }

    private fun startTimeToken(statContent: String?): String? =
        statContent?.substringAfterLast(") ", "")?.split(Regex("\\s+"))?.getOrNull(19)?.takeIf { it.isNotBlank() }

    companion object {
        val VERIFIED_BYPASS_NODES: Map<Pair<String, String>, Pair<String, String>> = mapOf(
            ("garnet" to "23122PCD1G") to ("/sys/class/power_supply/battery/battery_charging_enabled" to "0"),
            ("marble" to "23049PCD8G") to ("/sys/class/power_supply/battery/battery_charging_enabled" to "0"),
        )
    }
}
