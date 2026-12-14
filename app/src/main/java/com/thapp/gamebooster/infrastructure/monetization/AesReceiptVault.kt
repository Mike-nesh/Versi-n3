package com.thapp.gamebooster.infrastructure.monetization

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

@Singleton
class AesReceiptVault @Inject constructor() {
    fun seal(plaintext: ByteArray): ByteArray {
        require(plaintext.size <= MAX_PAYLOAD_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        return JSONObject()
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("ciphertext", Base64.encodeToString(cipher.doFinal(plaintext), Base64.NO_WRAP))
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    fun openReceiptEnvelope(envelope: ByteArray): ByteArray {
        require(envelope.size <= MAX_ENVELOPE_BYTES)
        val value = JSONObject(String(envelope, Charsets.UTF_8))
        val initializationVector = Base64.decode(value.getString("iv"), Base64.NO_WRAP)
        require(initializationVector.size == 12)
        val ciphertext = Base64.decode(value.getString("ciphertext"), Base64.NO_WRAP)
        require(ciphertext.size in 16..MAX_ENVELOPE_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, initializationVector))
        return cipher.doFinal(ciphertext).also { require(it.size <= MAX_PAYLOAD_BYTES) }
    }

    private fun encryptionKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }

    companion object {
        const val KEY_ALIAS = "gb_reward_receipt_cache_v2"
        const val MAX_PAYLOAD_BYTES = 65_536
        const val MAX_ENVELOPE_BYTES = 65_536
    }
}
