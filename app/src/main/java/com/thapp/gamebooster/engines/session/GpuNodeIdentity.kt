package com.thapp.gamebooster.engines.session

import java.io.File

object GpuNodeIdentity {

    fun isVerifiedAdreno(base: String): Boolean = try {
        val gpu = File("/sys/class/kgsl/kgsl-3d0")
        if (!gpu.exists()) false
        else {
            val canonical = File(base).canonicalFile
            val driverDevfreq = File(gpu, "devfreq").canonicalFile
            val linkedDevice = File(base, "device").canonicalFile
            canonical == driverDevfreq && linkedDevice == gpu.canonicalFile &&
                File(base, "governor").canonicalPath.startsWith(gpu.canonicalPath + "/")
        }
    } catch (_: Exception) { false }
}
