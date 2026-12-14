package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.R

import android.content.Context
import android.util.AtomicFile
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.infrastructure.persistence.rollback.JournalLayout
import com.thapp.gamebooster.infrastructure.persistence.rollback.RecoveryJournalCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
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
            val bytes = file.readFully()
            val entries = if (bytes.firstOrNull() == LEGACY_BINARY_MARKER) readLegacyBinary(bytes) else readText(bytes)
            require(entries.map { it.key }.distinct().size == entries.size) { context.getString(R.string
                .policy_message_duplicate_keys_9) }
            require(entries.all { TuningSpec.validValue(it.key, it.before) && TuningSpec.validValue(it.key,
                it.requested) }) {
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

    private fun readText(bytes: ByteArray): List<TuningEntry> {
        val entries = RecoveryJournalCodec.decode(LAYOUT, String(bytes, Charsets.UTF_8)).map { row ->
            val owner = row[OWNER_COLUMN].toInt()
            require(owner == NO_OWNER || owner > 0)
            TuningEntry(row[0], row[1], row[2], row[BOOT_COLUMN].toInt(), owner.takeIf { it > 0 })
        }
        require(entries.size <= MAX_ENTRIES)
        return entries
    }

    private fun readLegacyBinary(bytes: ByteArray): List<TuningEntry> =
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt()
            require(version in 1..2) {
                context.getString(R.string.policy_message_unknown_recovery_version_8)
            }
            val count = input.readInt()
            require(count in 0..MAX_ENTRIES)
            val entries = List(count) {
                val key = input.readUTF()
                val before = input.readUTF()
                val requested = input.readUTF()
                val boot = input.readInt()
                val storedOwner = if (version >= 2) input.readInt() else NO_OWNER
                require(storedOwner == NO_OWNER || storedOwner > 0)
                TuningEntry(key, before, requested, boot, storedOwner.takeIf { it > 0 })
            }
            require(input.read() == -1) { context.getString(R.string.policy_message_unexpected_journal_data_11) }
            entries
        }

    @Synchronized override fun save(entries: List<TuningEntry>) {

        if (cachedEntries == null) load()
        check(corruption == null) { context.getString(R.string
            .policy_message_a_corrupt_journal_cannot_be_overwritten_15) }
        require(entries.size <= MAX_ENTRIES && entries.map { it.key }.distinct().size == entries.size)
        require(entries.all { entry ->
            entry.ownerActionNumber?.let { it > 0 } ?: true
        })
        val stream = file.startWrite()
        try {
            val rows = entries.map {
                require(TuningSpec.validValue(it.key, it.before) && TuningSpec.validValue(it.key, it.requested))
                listOf(
                    it.key,
                    it.before,
                    it.requested,
                    it.boot.toString(),
                    (it.ownerActionNumber ?: NO_OWNER).toString(),
                )
            }
            stream.write(RecoveryJournalCodec.encode(LAYOUT, rows).toByteArray(Charsets.UTF_8))
            stream.flush()
            stream.fd.sync()
            file.finishWrite(stream)
            check(loadFromDisk() == entries) { context.getString(R.string
                .policy_message_recovery_journal_write_could_not_be_verified_16) }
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
        const val BOOT_COLUMN = 3
        const val OWNER_COLUMN = 4
        const val LEGACY_BINARY_MARKER: Byte = 0
        val LAYOUT = JournalLayout(
            header = "tuning-journal-v1",
            columns = 5,
            numericColumns = setOf(BOOT_COLUMN, OWNER_COLUMN),
        )
    }
}
