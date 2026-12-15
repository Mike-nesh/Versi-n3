package com.thapp.gamebooster.session.profile

import android.util.AtomicFile
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GameProfileStore(file: File) {
    data class Snapshot(
        val profiles: Map<String, GameProfile>,
        val selectedPackage: String?,
    )

    private val atomicFile = AtomicFile(file)

    @Synchronized
    fun load(): Snapshot {
        val base = atomicFile.baseFile
        val backup = File("${base.path}.bak")
        if (!base.exists() && !backup.exists()) {
            return Snapshot(emptyMap(), null)
        }
        val sealed = atomicFile.readFully()
        val body = NativeIpcBridge.codecTransform(NativeIpcBridge.CODEC_SNAPSHOT_OPEN, sealed)
        return unpackSnapshotBody(body)
    }

    @Synchronized
    fun save(snapshot: Snapshot) {
        val body = packSnapshotBody(snapshot)
        val sealed = NativeIpcBridge.codecTransform(NativeIpcBridge.CODEC_SNAPSHOT_SEAL, body)
        val stream = atomicFile.startWrite()
        try {
            stream.write(sealed)
            stream.flush()
            stream.fd.sync()
            atomicFile.finishWrite(stream)
            check(load() == snapshot) { "Profile snapshot readback verification failed." }
        } catch (error: Exception) {
            atomicFile.failWrite(stream)
            throw error
        }
    }

    @Synchronized
    fun backupAndReset(missingFileMessage: () -> String): File {
        val base = atomicFile.baseFile
        val bak = File("${base.path}.bak")
        val source = when {
            base.exists() -> base
            bak.exists() -> bak
            else -> error(missingFileMessage())
        }
        val parent = base.parentFile ?: error(missingFileMessage())
        val archived = File(parent, "${base.name}.corrupt-${System.currentTimeMillis()}")
        FileOutputStream(archived).use { out ->
            out.write(source.readBytes())
            out.flush()
            out.fd.sync()
        }
        if (base.exists()) check(base.delete()) { "Could not remove damaged profile file." }
        if (bak.exists()) check(bak.delete()) { "Could not remove damaged profile backup." }
        return archived
    }

    companion object {
        private const val FLAG_HAS_TARGET_FPS = 1 shl 0
        private const val FLAG_HAS_REFRESH_RATE = 1 shl 1
        private const val FLAG_HAS_RESOLUTION = 1 shl 2
        private const val FLAG_HAS_DNS = 1 shl 3
        private const val FLAG_DND_ENABLED = 1 shl 4
        private const val SNAPSHOT_FLAG_HAS_SELECTED = 1 shl 0

        fun encodeProfileToBase64(profile: GameProfile): String {
            val rawBody = ByteArrayOutputStream(128).also { writeProfileBody(it, profile) }.toByteArray()
            val encodedBytes = NativeIpcBridge.codecTransform(NativeIpcBridge.CODEC_PROFILE_SEAL_B64, rawBody)
            return String(encodedBytes, Charsets.US_ASCII)
        }

        fun decodeProfileFromBase64(encoded: String): GameProfile? = runCatching {
            val rawBody = NativeIpcBridge.codecTransform(
                NativeIpcBridge.CODEC_PROFILE_OPEN_B64,
                encoded.toByteArray(Charsets.US_ASCII),
            )
            val buf = ByteBuffer.wrap(rawBody).order(ByteOrder.LITTLE_ENDIAN)
            val profile = readProfileBody(buf)
            require(!buf.hasRemaining()) { "Unexpected trailing bytes in profile body." }
            profile
        }.getOrNull()

        private fun packSnapshotBody(snapshot: Snapshot): ByteArray {
            val out = ByteArrayOutputStream(32 + snapshot.profiles.size * 96)
            val hasSelected = snapshot.selectedPackage != null
            out.write(if (hasSelected) SNAPSHOT_FLAG_HAS_SELECTED else 0)
            writeU16Le(out, snapshot.profiles.size)
            writeLenUtf8(out, snapshot.selectedPackage.orEmpty())
            for (profile in snapshot.profiles.values) {
                writeProfileBody(out, profile)
            }
            return out.toByteArray()
        }

        private fun unpackSnapshotBody(body: ByteArray): Snapshot {
            val buf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
            val flags = buf.get().toInt() and 0xff
            val count = buf.short.toInt() and 0xffff
            val rawSelected = readLenUtf8(buf)
            val selected = if ((flags and SNAPSHOT_FLAG_HAS_SELECTED) != 0) rawSelected else null
            val profiles = LinkedHashMap<String, GameProfile>(count)
            repeat(count) {
                val profile = readProfileBody(buf)
                profiles[profile.packageName] = profile
            }
            require(!buf.hasRemaining()) { "Unexpected trailing bytes in snapshot body." }
            return Snapshot(profiles = profiles, selectedPackage = selected)
        }

        private fun writeProfileBody(out: ByteArrayOutputStream, profile: GameProfile) {
            var flags = 0
            if (profile.targetFps != null) flags = flags or FLAG_HAS_TARGET_FPS
            if (profile.preferredRefreshRateHz != null) flags = flags or FLAG_HAS_REFRESH_RATE
            if (profile.preferredResolution != null) flags = flags or FLAG_HAS_RESOLUTION
            if (profile.preferredDns != null) flags = flags or FLAG_HAS_DNS
            if (profile.doNotDisturbEnabled) flags = flags or FLAG_DND_ENABLED

            out.write(flags)
            out.write(thermalToByte(profile.thermalMode))
            out.write(profile.gameMode.systemValue)
            writeU16Le(out, profile.targetFps ?: 0)
            writeI32Le(out, profile.preferredRefreshRateHz?.toRawBits() ?: 0)
            writeLenUtf8(out, profile.packageName)
            writeLenUtf8(out, profile.displayName)
            writeLenUtf8(out, profile.preferredResolution.orEmpty())
            writeLenUtf8(out, profile.preferredDns.orEmpty())
        }

        private fun readProfileBody(buf: ByteBuffer): GameProfile {
            val flags = buf.get().toInt() and 0xff
            val thermal = byteToThermal(buf.get().toInt() and 0xff)
            val gameMode = byteToGameMode(buf.get().toInt() and 0xff)
            val rawFps = buf.short.toInt() and 0xffff
            val rawHzBits = buf.int
            val packageName = readLenUtf8(buf)
            val displayName = readLenUtf8(buf)
            val rawResolution = readLenUtf8(buf)
            val rawDns = readLenUtf8(buf)
            return GameProfile(
                packageName = packageName,
                displayName = displayName,
                targetFps = if ((flags and FLAG_HAS_TARGET_FPS) != 0) rawFps else null,
                preferredRefreshRateHz = if ((flags and FLAG_HAS_REFRESH_RATE) != 0) {
                    Float.fromBits(rawHzBits)
                } else {
                    null
                },
                preferredResolution = if ((flags and FLAG_HAS_RESOLUTION) != 0) rawResolution else null,
                thermalMode = thermal,
                preferredDns = if ((flags and FLAG_HAS_DNS) != 0) rawDns else null,
                doNotDisturbEnabled = (flags and FLAG_DND_ENABLED) != 0,
                gameMode = gameMode,
            )
        }

        private fun thermalToByte(mode: GameProfile.ThermalMode): Int = when (mode) {
            GameProfile.ThermalMode.SYSTEM_DEFAULT -> 0
            GameProfile.ThermalMode.BALANCED -> 1
            GameProfile.ThermalMode.PERFORMANCE -> 2
        }

        private fun byteToThermal(value: Int): GameProfile.ThermalMode = when (value) {
            0 -> GameProfile.ThermalMode.SYSTEM_DEFAULT
            1 -> GameProfile.ThermalMode.BALANCED
            2 -> GameProfile.ThermalMode.PERFORMANCE
            else -> throw IllegalArgumentException("Unknown thermal mode ordinal: $value")
        }

        private fun byteToGameMode(value: Int): GameProfile.GameMode = when (value) {
            GameProfile.GameMode.PERFORMANCE.systemValue -> GameProfile.GameMode.PERFORMANCE
            GameProfile.GameMode.BATTERY.systemValue -> GameProfile.GameMode.BATTERY
            else -> throw IllegalArgumentException("Unknown game mode value: $value")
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
