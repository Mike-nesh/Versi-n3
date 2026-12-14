package com.thapp.gamebooster.session.detection

internal class VisibleActivityTracker {
    private data class Record(
        val pkg: String,
        val resumedAt: Long,
        val resumed: Boolean,
        val mayHaveMultipleInstances: Boolean,
        val ambiguous: Boolean = false,
        val ambiguousStop: Boolean = false,
    )

    private val records = linkedMapOf<String, Record>()

    fun clear() = records.clear()

    fun resumed(pkg: String, component: String, timestamp: Long) {

        val staleCutoff = timestamp - STALE_UNPAUSED_WINDOW_MILLIS
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.pkg != pkg && entry.value.resumedAt < staleCutoff) {
                iterator.remove()
            }
        }
        val previous = records[component]
        records[component] = Record(pkg, timestamp, true, previous != null)
    }

    fun paused(component: String) {
        records[component]?.let {
            records[component] = it.copy(resumed = false, ambiguous = it.mayHaveMultipleInstances || it.ambiguous)
        }
    }

    fun stopped(component: String) {
        val record = records[component] ?: return
        if (record.resumed || record.mayHaveMultipleInstances || record.ambiguous) {

            records[component] = record.copy(resumed = false, ambiguous = true, ambiguousStop = true)
        } else {
            records.remove(component)
        }
    }

    fun isVisible(pkg: String): Boolean = records.values.any { it.pkg == pkg && !it.ambiguousStop }
    fun hasAmbiguousVisibility(pkg: String): Boolean = records.values.any { it.pkg == pkg && it.ambiguousStop }

    fun foreground(): Pair<String, Long>? {
        val resumed = records.values.filter { it.resumed && !it.ambiguous }.groupBy { it.pkg }
        if (resumed.size != 1) return null
        val latest = resumed.values.single().maxByOrNull { it.resumedAt } ?: return null
        return latest.pkg to latest.resumedAt
    }

    private companion object {
        const val STALE_UNPAUSED_WINDOW_MILLIS = 30 * 60 * 1000L
    }
}
