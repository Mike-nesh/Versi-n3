package com.thapp.gamebooster.privileged.root

import java.io.File

enum class RootImplementation { MAGISK, KERNEL_SU, APATCH, UNKNOWN }

object RootIdentity {
    fun classify(version: String?): RootImplementation {
        val text = version?.trim()?.takeIf { it.length in 1..512 } ?: return RootImplementation.UNKNOWN
        if (text.none(Char::isDigit) ||
            text.contains("denied", ignoreCase = true) ||
            text.contains("error", ignoreCase = true)) {
            return RootImplementation.UNKNOWN
        }
        val matches = listOf(
            RootImplementation.MAGISK to Regex("\\bmagisk(?:su)?\\b", RegexOption.IGNORE_CASE),
            RootImplementation.KERNEL_SU to Regex("\\b(?:kernelsu|kernel.?su|ksu)\\b", RegexOption.IGNORE_CASE),
            RootImplementation.APATCH to Regex("\\b(?:apatch|apd)\\b", RegexOption.IGNORE_CASE),
        ).filter { (_, marker) -> marker.containsMatchIn(text) }
        return matches.singleOrNull()?.first ?: RootImplementation.UNKNOWN
    }

    fun findSu(): String? {

        val fixed = listOf(
            "/debug_ramdisk/su",
            "/sbin/su",
            "/su/bin/su",
            "/magisk/.core/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
            "/data/adb/magisk/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/vendor/bin/su",
        )
        val inherited = System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .asSequence()
            .filter { it.startsWith('/') && !it.contains("..") && it.matches(Regex("/[A-Za-z0-9_./:+-]+")) }
            .map { it.trimEnd('/') + "/su" }
            .toList()
        return (fixed + inherited).distinct().firstOrNull { path ->
            runCatching { File(path).isFile && File(path).canExecute() }.getOrDefault(false)
        }
    }
}
