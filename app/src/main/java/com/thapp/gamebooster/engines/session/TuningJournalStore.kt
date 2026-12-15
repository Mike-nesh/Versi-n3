package com.thapp.gamebooster.engines.session

import android.content.Context
import android.util.AtomicFile
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TuningJournalStore @Inject constructor(@ApplicationContext private val context: Context) : TuningJournal {
    internal val transactionMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile internal var activeActionNumber: Int? = null
    private val file = AtomicFile(File(context.noBackupFilesDir, "tuning-recovery.v1"))

    @Volatile private var corruption: String? = null
    @Volatile private var cachedEntries: List<TuningEntry>? = null

    override fun corruptionReport(): String? = corruption

    @Synchronized override fun load(): List<TuningEntry> {
        if (corruption == null) {
            cachedEntries?.let { return it }
        }
        return loadFromDisk().also { loaded ->
            if (corruption == null) cachedEntries = loaded
        }
    }

    private fun loadFromDisk(): List<TuningEntry> {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return emptyList()
        return try {
            val sealed = file.readFully()
            val body = NativeIpcBridge.codecTransform(NativeIpcBridge.CODEC_TUNING_JOURNAL_OPEN, sealed)
            val entries = unpackTuningBody(body)
            require(entries.size <= MAX_ENTRIES)
            require(entries.map { it.key }.distinct().size == entries.size) {
                context.getString(R.string.policy_message_duplicate_keys_9)
            }
            require(entries.all { TuningSpec.validValue(it.key, it.before) && TuningSpec.validValue(it.key, it.requested) }) {
                context.getString(R.string.policy_message_invalid_recovery_state_10)
            }
            corruption = null
            entries
        } catch (error: Exception) {
            android.util.Log.e("TuningJournalStore", "Error loading journal, keeping corrupted backup", error)
            corruption = "${error.javaClass.simpleName}: ${error.message}"
            emptyList()
        }
    }

    @Synchronized override fun save(entries: List<TuningEntry>) {
        if (cachedEntries == null) load()
        check(corruption == null) {
            context.getString(R.string.policy_message_a_corrupt_journal_cannot_be_overwritten_15)
        }
        require(entries.size <= MAX_ENTRIES && entries.map { it.key }.distinct().size == entries.size)
        require(entries.all { entry -> entry.ownerActionNumber?.let { it > 0 } ?: true })
        for (entry in entries) {
            require(TuningSpec.validValue(entry.key, entry.before) && TuningSpec.validValue(entry.key, entry.requested))
        }

        val rawBody = packTuningBody(entries)
        val sealed = NativeIpcBridge.codecTransform(NativeIpcBridge.CODEC_TUNING_JOURNAL_SEAL, rawBody)

        val stream = file.startWrite()
        try {
            stream.write(sealed)
            stream.flush()
            stream.fd.sync()
            file.finishWrite(stream)
            check(loadFromDisk() == entries) {
                context.getString(R.string.policy_message_recovery_journal_write_could_not_be_verified_16)
            }
            cachedEntries = entries
        } catch (error: Exception) {
            cachedEntries = null
            file.failWrite(stream)
            throw error
        }
    }

    private companion object {
        const val MAX_ENTRIES = 128
        const val NO_OWNER = -1

        fun packTuningBody(entries: List<TuningEntry>): ByteArray {
            val out = ByteArrayOutputStream(2 + entries.size * 48)
            writeU16Le(out, entries.size)
            for (entry in entries) {
                writeLenUtf8(out, entry.key)
                writeLenUtf8(out, entry.before)
                writeLenUtf8(out, entry.requested)
                writeI32Le(out, entry.boot)
                writeI32Le(out, entry.ownerActionNumber ?: NO_OWNER)
            }
            return out.toByteArray()
        }

        fun unpackTuningBody(body: ByteArray): List<TuningEntry> {
            val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
            val count = buf.short.toInt() and 0xffff
            val entries = List(count) {
                val key = readLenUtf8(buf)
                val before = readLenUtf8(buf)
                val requested = readLenUtf8(buf)
                val boot = buf.int
                val owner = buf.int
                require(owner == NO_OWNER || owner > 0)
                TuningEntry(key, before, requested, boot, owner.takeIf { it > 0 })
            }
            require(!buf.hasRemaining()) { "Unexpected trailing bytes in tuning journal body." }
            return entries
        }

        fun writeU16Le(out: ByteArrayOutputStream, value: Int) {
            require(value in 0..0xffff)
            out.write(value and 0xff)
            out.write((value ushr 8) and 0xff)
        }

        fun writeI32Le(out: ByteArrayOutputStream, value: Int) {
            out.write(value and 0xff)
            out.write((value ushr 8) and 0xff)
            out.write((value ushr 16) and 0xff)
            out.write((value ushr 24) and 0xff)
        }

        fun writeLenUtf8(out: ByteArrayOutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            writeU16Le(out, bytes.size)
            out.write(bytes)
        }

        fun readLenUtf8(buf: ByteBuffer): String {
            val len = buf.short.toInt() and 0xffff
            if (len == 0) return ""
            val bytes = ByteArray(len)
            buf.get(bytes)
            return String(bytes, Charsets.UTF_8)
        }
    }
}
