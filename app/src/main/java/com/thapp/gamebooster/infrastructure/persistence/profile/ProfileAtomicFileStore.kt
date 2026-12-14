package com.thapp.gamebooster.infrastructure.persistence.profile

import com.thapp.gamebooster.session.profile.GameProfileStore
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class ProfileAtomicFileStore(private val file: File) {
    fun load(): GameProfileStore.Snapshot {
        if (!file.exists()) return GameProfileStore.Snapshot(emptyMap(), null)
        require(file.length() <= MAX_STORE_BYTES) { "Profile store exceeds size limit" }
        return DataInputStream(file.inputStream().buffered()).use(GameProfileBinaryCodec::read)
    }

    fun save(snapshot: GameProfileStore.Snapshot) {
        GameProfileBinaryCodec.validateSnapshot(snapshot)
        val parent = requireNotNull(file.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "Cannot create profile directory" }
        val temporary = File.createTempFile(file.name, ".tmp", parent)
        try {
            FileOutputStream(temporary).use { stream ->
                val output = DataOutputStream(stream)
                GameProfileBinaryCodec.write(output, snapshot)
                output.flush()
                stream.fd.sync()
            }
            require(temporary.length() <= MAX_STORE_BYTES) { "Profile store exceeds size limit" }
            replaceSafely(temporary, parent)
        } finally {
            temporary.delete()
        }
    }

    fun backupAndReset(missingFileMessage: () -> String): File {
        require(file.isFile, missingFileMessage)
        val backup = File.createTempFile("game_profiles_recovery_", ".bak", requireNotNull(file.parentFile))
        FileOutputStream(backup).use { output ->
            file.inputStream().use { it.copyTo(output) }
            output.fd.sync()
        }
        save(GameProfileStore.Snapshot(emptyMap(), null))
        return backup
    }

    private fun replaceSafely(temporary: File, parent: File) {
        if (temporary.renameTo(file)) return
        if (!file.exists()) throw IOException("Cannot replace profile store")
        val backup = File.createTempFile(file.name, ".backup", parent)
        var committed = false
        var originalRemoved = false
        var restored = false
        try {
            FileOutputStream(backup).use { output ->
                file.inputStream().use { it.copyTo(output) }
                output.fd.sync()
            }
            if (!file.delete()) throw IOException("Cannot replace the original profile store")
            originalRemoved = true
            if (!temporary.renameTo(file)) throw IOException("Cannot replace profile store")
            committed = true
        } finally {
            if (!committed && originalRemoved) {
                restored = backup.renameTo(file)
                if (!restored) {
                    FileOutputStream(file).use { output ->
                        backup.inputStream().use { it.copyTo(output) }
                        output.fd.sync()
                    }
                    restored = true
                }
            }
            if (committed || restored || !originalRemoved) backup.delete()
        }
    }

    companion object {
        const val MAX_STORE_BYTES = 4L * 1024L * 1024L
    }
}
