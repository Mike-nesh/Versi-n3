package com.thapp.gamebooster.infrastructure.compat.detector

import android.os.Build
import com.thapp.gamebooster.core.shell.LocalProcessReader
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RomDetector @Inject constructor(
    private val localProcessReader: LocalProcessReader,
) {
    @Volatile
    private var cachedRomName: String? = null

    fun detectRomName(): String = cachedRomName ?: detectRomNameUncached().also { cachedRomName = it }

    private fun detectRomNameUncached(): String {
        val hyperOsVersion = readSystemProperty("ro.mi.os.version.incremental")
            ?: readSystemProperty("ro.mi.os.version.name")
        if (!hyperOsVersion.isNullOrBlank()) {
            return "Xiaomi HyperOS ($hyperOsVersion)"
        }

        val miuiVersion = readSystemProperty("ro.miui.ui.version.name")
            ?: readSystemProperty("ro.miui.ui.version.code")
        if (!miuiVersion.isNullOrBlank()) {
            val incremental = readSystemProperty("ro.build.version.incremental").orEmpty()
            return if (incremental.isNotBlank()) {
                "MIUI $miuiVersion ($incremental)"
            } else {
                "MIUI $miuiVersion"
            }
        }

        val oneUiVersion = readSystemProperty("ro.build.version.oneui")
        if (!oneUiVersion.isNullOrBlank()) {
            return "Samsung One UI (${formatOneUiVersion(oneUiVersion)})"
        }

        val lineageVersion = readSystemProperty("ro.lineage.version")
            ?: readSystemProperty("ro.modversion")
        if (!lineageVersion.isNullOrBlank()) {
            return "Custom ROM ($lineageVersion)"
        }

        val oplusRom = readSystemProperty("ro.build.version.oplusrom")
        if (!oplusRom.isNullOrBlank()) {
            return "ColorOS / OxygenOS ($oplusRom)"
        }

        val motoBuild = readSystemProperty("ro.mot.build.customerid")
        if (!motoBuild.isNullOrBlank() || Build.MANUFACTURER.equals("motorola", ignoreCase = true)) {
            return "Motorola Android (${Build.DISPLAY})"
        }

        if (Build.MANUFACTURER.equals("Google", ignoreCase = true)) {
            return "Google Pixel UI (${Build.DISPLAY})"
        }

        return Build.DISPLAY
            .orEmpty()
            .trim()
            .ifBlank { "Android ${Build.VERSION.RELEASE}" }
    }

    private fun formatOneUiVersion(raw: String): String {
        val code = raw.toIntOrNull() ?: return raw
        val major = code / 10_000
        val minor = (code % 10_000) / 100
        return if (major > 0) "$major.$minor" else raw
    }

    private fun readSystemProperty(key: String): String? {
        val safeKey = key.trim().takeIf { it.matches(PROPERTY_KEY_REGEX) } ?: return null
        val output = localProcessReader.executeLocalCommand(com.thapp.gamebooster.core.shell.LocalQuery
            .Property(safeKey), timeoutMillis = 500L)
        if (!output.isSuccess) return null
        return output.stdout.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
    }

    private companion object {
        val PROPERTY_KEY_REGEX = Regex("^[a-zA-Z0-9_.-]+$")
    }
}
