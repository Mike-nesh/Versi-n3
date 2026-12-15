package com.thapp.gamebooster.engines.session

import android.content.Context
import android.content.SharedPreferences
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton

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
        val records = if (raw.isBlank()) {
            emptyList()
        } else {
            runCatching { decodeRecords(raw) }.getOrDefault(emptyList())
        }
        val out = linkedMapOf<String, ExtendedRecoveryRecord>()
        records.forEach { out[it.key] = it }
        cachedMap = out
        return out
    }

    private fun decodeRecords(encoded: String): List<ExtendedRecoveryRecord> {
        val body = NativeIpcBridge.codecTransform(
            NativeIpcBridge.CODEC_EXTENDED_JOURNAL_OPEN_B64,
            encoded.toByteArray(Charsets.US_ASCII),
        )
        val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        val count = buf.short.toInt() and 0xffff
        val records = List(count) {
            val key = readLenUtf8(buf)
            val kind = readLenUtf8(buf)
            val previousValue = readLenUtf8(buf)
            val extra = readLenUtf8(buf)
            val owner = buf.int
            require(owner == NO_OWNER || owner > 0)
            ExtendedRecoveryRecord(
                key = key,
                kind = kind,
                previousValue = previousValue,
                extra = extra,
                ownerActionNumber = owner.takeIf { it > 0 },
            )
        }
        require(!buf.hasRemaining()) { "Unexpected trailing bytes in extended journal body." }
        return records
    }

    private fun saveMap(map: Map<String, ExtendedRecoveryRecord>): Boolean {
        if (map.isEmpty()) {
            val cleared = prefs.edit().remove(KEY_RECORDS).commit()
            cachedMap = if (cleared) emptyMap() else null
            return cleared
        }
        val rawBody = packRecords(map.values.toList())
        val sealedBytes = NativeIpcBridge.codecTransform(
            NativeIpcBridge.CODEC_EXTENDED_JOURNAL_SEAL_B64,
            rawBody,
        )
        val encoded = String(sealedBytes, Charsets.US_ASCII)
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
        private const val KEY_RECORDS = "records_bin_v1"
        private const val NO_OWNER = -1

        private fun packRecords(records: List<ExtendedRecoveryRecord>): ByteArray {
            val out = ByteArrayOutputStream(2 + records.size * 48)
            writeU16Le(out, records.size)
            for (record in records) {
                writeLenUtf8(out, record.key)
                writeLenUtf8(out, record.kind)
                writeLenUtf8(out, record.previousValue)
                writeLenUtf8(out, record.extra)
                writeI32Le(out, record.ownerActionNumber ?: NO_OWNER)
            }
            return out.toByteArray()
        }

        private fun writeU16Le(out: ByteArrayOutputStream, value: Int) {
            require(value in 0..0xffff)
            out.write(value and 0xff)
            out.write((value ushr 8) and 0xff)
        }

        private fun writeI32Le(out: ByteArrayOutputStream, value: Int) {
            out.write(value and 0xff)
            out.write((value ushr 8) and 0xff)
            out.write((value ushr 16) and 0xff)
            out.write((value ushr 24) and 0xff)
        }

        private fun writeLenUtf8(out: ByteArrayOutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            writeU16Le(out, bytes.size)
            out.write(bytes)
        }

        private fun readLenUtf8(buf: ByteBuffer): String {
            val len = buf.short.toInt() and 0xffff
            if (len == 0) return ""
            val bytes = ByteArray(len)
            buf.get(bytes)
            return String(bytes, Charsets.UTF_8)
        }
    }
}
