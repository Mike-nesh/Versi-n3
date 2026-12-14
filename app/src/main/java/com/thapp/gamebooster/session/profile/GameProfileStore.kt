package com.thapp.gamebooster.session.profile

import com.thapp.gamebooster.infrastructure.persistence.profile.ProfileAtomicFileStore
import java.io.File

class GameProfileStore(file: File) {
    data class Snapshot(
        val profiles: Map<String, GameProfile>,
        val selectedPackage: String?,
    )

    private val storage = ProfileAtomicFileStore(file)

    fun load(): Snapshot = storage.load()

    fun save(snapshot: Snapshot) {
        storage.save(snapshot)
    }

    fun backupAndReset(missingFileMessage: () -> String): File =
        storage.backupAndReset(missingFileMessage)
}
