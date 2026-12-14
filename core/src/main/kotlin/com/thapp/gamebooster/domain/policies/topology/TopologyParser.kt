package com.thapp.gamebooster.domain.policies.topology

object TopologyParser {
    fun cpus(raw: String?): List<Int>? {
        if (raw.isNullOrBlank()) return null
        val result = sortedSetOf<Int>()
        for (token in raw.trim().split(Regex("[,\\s]+"))) {
            val match = Regex("(\\d+)(?:-(\\d+))?").matchEntire(token) ?: return null
            val start = match.groupValues[1].toIntOrNull() ?: return null
            val end = match.groupValues[2].ifEmpty { match.groupValues[1] }.toIntOrNull() ?: return null
            if (start !in 0..4095 || end !in start..4095) return null
            result.addAll(start..end)
        }
        return result.toList()
    }

    fun frequencies(raw: String?): List<Long>? {
        val tokens = splitTopologyWords(raw) ?: return null
        val values = tokens.map { token -> token.toLongOrNull()?.takeIf { it > 0 } ?: return null }
        return values.distinct().sorted()
    }

    fun splitTopologyWords(raw: String?): List<String>? = raw?.trim()?.takeIf { it.isNotEmpty() }
        ?.split(Regex("\\s+"))?.distinct()

    fun frequency(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it > 0 }
}
