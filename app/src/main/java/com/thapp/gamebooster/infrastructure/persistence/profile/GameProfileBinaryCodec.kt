package com.thapp.gamebooster.infrastructure.persistence.profile

import android.util.Base64
import com.thapp.gamebooster.session.profile.GameProfile
import com.thapp.gamebooster.session.profile.GameProfileStore
import com.thapp.gamebooster.session.profile.ProfileDefaults
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

object GameProfileBinaryCodec {
    fun read(input: DataInputStream): GameProfileStore.Snapshot {
        val version = input.readInt()
        require(version in 1..2) { "Unsupported profile store version" }
        val selected = input.readUTF().ifEmpty { null }
        val count = input.readInt()
        require(count in 0..1000) { "Invalid profile count" }
        val profiles = linkedMapOf<String, GameProfile>()
        repeat(count) {
            val profile = GameProfile(
                packageName = input.readUTF(),
                displayName = input.readUTF(),
                targetFps = input.readInt().takeUnless { it == -1 },
                preferredRefreshRateHz = input.readFloat().takeUnless { it == -1f },
                preferredResolution = input.readUTF().ifEmpty { null },
                thermalMode = GameProfile.ThermalMode.valueOf(input.readUTF()),
                preferredDns = input.readUTF().ifEmpty { null },
                doNotDisturbEnabled = input.readBoolean(),
                gameMode = if (version >= 2) GameProfile.GameMode.valueOf(input.readUTF())
                    else GameProfile.GameMode.PERFORMANCE,
            )
            validateProfile(profile)
            require(profiles.put(profile.packageName, profile) == null) { "Duplicate profile" }
        }
        require(input.read() == -1) { "Trailing profile data" }
        require(selected == null || selected in profiles) { "Missing selected profile" }
        return GameProfileStore.Snapshot(profiles, selected)
    }

    fun write(output: DataOutputStream, snapshot: GameProfileStore.Snapshot) {
        validateSnapshot(snapshot)
        output.writeInt(2)
        output.writeUTF(snapshot.selectedPackage.orEmpty())
        output.writeInt(snapshot.profiles.size)
        for (profile in snapshot.profiles.values) {
            output.writeUTF(profile.packageName)
            output.writeUTF(profile.displayName)
            output.writeInt(profile.targetFps ?: -1)
            output.writeFloat(profile.preferredRefreshRateHz ?: -1f)
            output.writeUTF(profile.preferredResolution.orEmpty())
            output.writeUTF(profile.thermalMode.name)
            output.writeUTF(profile.preferredDns.orEmpty())
            output.writeBoolean(profile.doNotDisturbEnabled)
            output.writeUTF(profile.gameMode.name)
        }
    }

    fun encode(profile: GameProfile): String {
        val bytes = ByteArrayOutputStream()
        val single = GameProfileStore.Snapshot(mapOf(profile.packageName to profile), null)
        DataOutputStream(bytes).use { write(it, single) }
        return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    fun decode(encoded: String): GameProfile? = runCatching {
        read(DataInputStream(ByteArrayInputStream(Base64.decode(encoded, Base64.NO_WRAP)))).profiles.values.single()
    }.getOrNull()

    fun validateSnapshot(snapshot: GameProfileStore.Snapshot) {
        require(snapshot.profiles.size <= 1000)
        require(snapshot.selectedPackage == null || snapshot.selectedPackage in snapshot.profiles) {
            "Missing selected profile" }
        for ((key, profile) in snapshot.profiles) {
            require(key == profile.packageName) { "Profile key does not match package" }
            validateProfile(profile)
        }
    }

    private fun validateProfile(profile: GameProfile) {
        require(profile.packageName.isNotBlank() && profile.displayName.isNotBlank())
        require(ProfileDefaults.isValidTargetFps(profile.targetFps))
        require(profile.preferredRefreshRateHz == null ||
            (profile.preferredRefreshRateHz.isFinite() && profile.preferredRefreshRateHz in 30f..360f))
    }
}
