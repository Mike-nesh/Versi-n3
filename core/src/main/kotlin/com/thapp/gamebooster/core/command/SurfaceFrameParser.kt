package com.thapp.gamebooster.core.command

object SurfaceFrameParser {
    fun timestamps(output: String): List<Long> = output.lineSequence().drop(1).mapNotNull { line ->
        val columns = line.trim().split(Regex("\\s+"))
        if (columns.size != 3) null else columns[1].toLongOrNull()?.takeIf { it > 0 && it != Long.MAX_VALUE }
    }.distinct().sorted().toList()

    fun candidateLayersForPackage(listOutput: String, packageName: String): List<String> {
        val matching = listOutput.lineSequence()
            .map(String::trim)
            .filter { validLayer(it) && (it.contains("$packageName/") || it.contains("[$packageName]")) }
            .distinct()
            .toList()
        if (matching.size <= 1) return matching
        val blastLayers = matching.filter { it.contains("(BLAST)") || it.contains("BLAST") }
        return if (blastLayers.isNotEmpty()) {
            blastLayers + matching.filterNot { it in blastLayers }
        } else {
            matching
        }
    }

    fun validLayer(layer: String): Boolean = layer.startsWith("SurfaceView") && layer.length in 1..512 &&
            layer.all { it.isLetterOrDigit() || it in " ._:/[]()#@+-=" }

    fun latencyCommand(layer: String): String {
        require(validLayer(layer))
        return "dumpsys SurfaceFlinger --latency '$layer'"
    }

    fun allows(command: String): Boolean = command == "dumpsys SurfaceFlinger --list" ||
            command.startsWith("dumpsys SurfaceFlinger --latency '") && command.endsWith("'") &&
            validLayer(command.removePrefix("dumpsys SurfaceFlinger --latency '").removeSuffix("'"))
}
