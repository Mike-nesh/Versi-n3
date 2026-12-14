package com.thapp.gamebooster.privileged.root

import java.io.ByteArrayOutputStream

internal class FirstMatchingLine(private val pattern: Regex) {
    private val pending = ByteArrayOutputStream()
    private var found = false
    private var oversized = false
    fun acceptOutputChunk(bytes: ByteArray, count: Int, output: ByteArrayOutputStream) {
        if (found) return
        for (index in 0 until count) {
            val b = bytes[index]
            if (b == 10.toByte()) {
                if (!oversized) {
                    val line = pending.toString("UTF-8").trimEnd('\r')
                    if (pattern.matches(line)) { output.write(line.toByteArray(Charsets.UTF_8)); found = true; return }
                }
                pending.reset(); oversized = false
            } else if (pending.size() < 1024) pending.write(b.toInt()) else oversized = true
        }
    }
}
