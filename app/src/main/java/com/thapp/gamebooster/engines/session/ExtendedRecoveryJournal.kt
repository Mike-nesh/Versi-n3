package com.thapp.gamebooster.engines.session

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.thapp.gamebooster.infrastructure.persistence.rollback.JournalLayout
import com.thapp.gamebooster.infrastructure.persistence.rollback.RecoveryJournalCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

data class ExtendedRecoveryRecord(
    val key: String,
    val kind: String,
    val previousValue: String,
    val extra: String = "",
    val ownerActionNumber: Int? = null,
)

@Singleton
@android.annotation.SuppressLint("UseKtx")
class ExtendedRecoveryJournal @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var cachedMap: Map<String, ExtendedRecoveryRecord>? = null

    @Volatile
    internal var activeActionNumber: Int? = null

    @Synchronized
    fun recordRecoveryEntry(entry: ExtendedRecoveryRecord): Boolean {
        val all = loadMap().toMutableMap()
        val owner = entry.ownerActionNumber ?: activeActionNumber
        val existing = all[entry.key]
        if (existing != null) {
            if (existing.ownerActionNumber != owner) return false
            return saveMap(all)
        }
        all[entry.key] = entry.copy(ownerActionNumber = owner)
        return saveMap(all)
    }

    @Synchronized
    fun recordAll(entries: List<ExtendedRecoveryRecord>): Boolean {
        val all = loadMap().toMutableMap()
        for (entry in entries) {
            val owner = entry.ownerActionNumber ?: activeActionNumber
            val existing = all[entry.key]
            if (existing != null) {
                if (existing.ownerActionNumber != owner) return false
            } else {
                all[entry.key] = entry.copy(ownerActionNumber = owner)
            }
        }
        return saveMap(all)
    }

    @Synchronized
    fun remove(key: String): Boolean {
        val all = loadMap().toMutableMap()
        if (all.remove(key) == null) return true
        return saveMap(all)
    }

    @Synchronized
    fun loadAll(): List<ExtendedRecoveryRecord> = loadMap().values.toList()

    @Synchronized
    fun hasPending(): Boolean = loadMap().isNotEmpty()

    private fun loadMap(): Map<String, ExtendedRecoveryRecord> {
        cachedMap?.let { return it }
        val raw = prefs.getString(KEY_RECORDS, null).orEmpty()
        val records = when {
            raw.isBlank() -> emptyList()
            raw.startsWith(LEGACY_JSON_PREFIX) -> runCatching { decodeLegacyJson(raw) }.getOrDefault(emptyList())
            else -> runCatching { decodeRows(raw) }.getOrDefault(emptyList())
        }
        val out = linkedMapOf<String, ExtendedRecoveryRecord>()
        records.forEach { out[it.key] = it }
        cachedMap = out
        return out
    }

    private fun decodeRows(raw: String): List<ExtendedRecoveryRecord> =
        RecoveryJournalCodec.decode(LAYOUT, raw).map { row ->
            ExtendedRecoveryRecord(
                key = row[0],
                kind = row[1],
                previousValue = row[2],
                extra = row[3],
                ownerActionNumber = row[4].toInt().takeIf { it > 0 },
            )
        }

    private fun decodeLegacyJson(raw: String): List<ExtendedRecoveryRecord> {
        val obj = JSONObject(raw)
        return obj.keys().asSequence().mapNotNull { k ->
            obj.optJSONObject(k)?.let { item ->
                ExtendedRecoveryRecord(
                    key = k,
                    kind = item.optString("kind"),
                    previousValue = item.optString("prev"),
                    extra = item.optString("extra"),
                    ownerActionNumber = item.optInt("action", -1).takeIf { it > 0 },
                )
            }
        }.toList()
    }

    private fun saveMap(map: Map<String, ExtendedRecoveryRecord>): Boolean {
        if (map.isEmpty()) {
            val cleared = prefs.edit().remove(KEY_RECORDS).commit()
            cachedMap = if (cleared) emptyMap() else null
            return cleared
        }
        val encoded = RecoveryJournalCodec.encode(
            LAYOUT,
            map.map { (k, v) -> listOf(k, v.kind, v.previousValue, v.extra, (v.ownerActionNumber ?: -1).toString()) },
        )
        val saved = prefs.edit().putString(KEY_RECORDS, encoded).commit() &&
            prefs.getString(KEY_RECORDS, null) == encoded
        cachedMap = if (saved) map.toMap() else null
        return saved
    }

    companion object {
        const val KIND_NETPOLICY = "netpolicy"
        const val KIND_APPOP = "appop"
        const val KIND_WIFICTL_SCAN = "wifictl_scan"
        const val KIND_WIFICTL_PS = "wifictl_ps"
        const val KIND_AFFINITY = "affinity"
        const val KIND_PRIORITY = "priority"
        private const val PREFS_NAME = "gb_extended_recovery_v1"
        private const val KEY_RECORDS = "records_json"
        private const val LEGACY_JSON_PREFIX = "{"
        private val LAYOUT = JournalLayout(header = "extended-journal-v1", columns = 5, numericColumns = setOf(4))
    }
}
