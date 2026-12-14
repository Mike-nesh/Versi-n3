package com.thapp.gamebooster.infrastructure.compat.detector

import android.os.Build
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SocDetector @Inject constructor() {

    fun detectSocName(): String? {
        val socManufacturer = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER else null)
            .orEmpty()
            .trim()
            .takeUnless { value -> value.equals(Build.UNKNOWN, ignoreCase = true) || value.isBlank() }

        val socModel = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else null)
            .orEmpty()
            .trim()
            .takeUnless { value -> value.equals(Build.UNKNOWN, ignoreCase = true) || value.isBlank() }

        val combinedApi = listOfNotNull(socManufacturer, socModel)
            .distinct()
            .joinToString(separator = " ")
            .trim()

        if (combinedApi.isNotBlank()) {
            return combinedApi
        }

        val cpuInfoHardware = readCpuInfoHardware()
        if (!cpuInfoHardware.isNullOrBlank()) {
            return cpuInfoHardware
        }

        return Build.HARDWARE
            .orEmpty()
            .trim()
            .takeUnless { value -> value.equals(Build.UNKNOWN, ignoreCase = true) || value.isBlank() }
    }

    private fun readCpuInfoHardware(): String? {
        val cpuInfoFile = File("/proc/cpuinfo")
        if (!cpuInfoFile.exists() || !cpuInfoFile.canRead()) return null

        return try {
            cpuInfoFile.useLines { lines ->
                lines.firstNotNullOfOrNull { line ->
                    val parts = line.split(":", limit = 2)
                    if (parts.size == 2) {
                        val key = parts[0].trim().lowercase()
                        val value = parts[1].trim()
                        if ((key == "hardware" || key == "model name") && value.isNotBlank()) {
                            value
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                }
            }
        } catch (_: Exception) { null }
    }
}
