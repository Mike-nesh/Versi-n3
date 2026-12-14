package com.thapp.gamebooster.privileged.adb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.ByteArrayInputStream
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import okhttp3.tls.HeldCertificate

private const val ONE_DAY_MS = 86_400_000L
private const val CERT_LIFETIME_DAYS = 365L * 5L
private const val CERT_RENEWAL_WINDOW_DAYS = 30L

internal fun issuePortableAdbCertificate(
    keyPair: KeyPair,
    currentTimeMs: Long,
): X509Certificate = HeldCertificate.Builder()
    .commonName("Gamebooster ADB TLS")
    .keyPair(keyPair)
    .validityInterval(
        currentTimeMs - ONE_DAY_MS,
        currentTimeMs + CERT_LIFETIME_DAYS * ONE_DAY_MS,
    )
    .build().certificate

internal fun portableAdbCertificateNeedsRenewal(
    certificate: X509Certificate,
    currentTimeMs: Long,
): Boolean {
    if (certificate.notBefore.time > currentTimeMs) throw CertificateNotYetValidException()
    return certificate.notAfter.time - currentTimeMs <=
        CERT_RENEWAL_WINDOW_DAYS * ONE_DAY_MS
}

class EncryptedAdbTlsCredential(
    private val context: Context,
    private val testNamespaceSuffix: String = "",
) {
    init {
        require(testNamespaceSuffix.isEmpty() ||
            testNamespaceSuffix.matches(Regex("_test_[a-z0-9_]{1,32}")))
    }
    data class Material(val certificate: X509Certificate, val privateKey: PrivateKey)

    private val prefs by lazy {
        context.getSharedPreferences(
            "gb_adb_tls_portable_credential_v1" + testNamespaceSuffix,
            Context.MODE_PRIVATE,
        )
    }
    private val keyAlias = "gb_adb_tls_portable_wrap_v1" + testNamespaceSuffix
    private val aad = "com.thapp.gamebooster/adb-tls-portable-v1".toByteArray(Charsets.US_ASCII)
    @Volatile private var cached: Material? = null

    @Synchronized
    fun loadOrCreate(): Material {
        cached?.let { return validate(it).also { validated -> cached = validated } }
        val storedCert = prefs.getString("certificate", null)
        val storedIv = prefs.getString("iv", null)
        val storedCiphertext = prefs.getString("encrypted_pkcs8", null)
        val hasAny = storedCert != null || storedIv != null || storedCiphertext != null

        if (hasAny) {
            if (storedCert == null || storedIv == null || storedCiphertext == null) {
                throw GeneralSecurityException("Portable ADB credential is incomplete")
            }
            val cert = parseCertificate(decode(storedCert))
            val iv = decode(storedIv)
            if (iv.size != 12) throw GeneralSecurityException("Invalid credential nonce")
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            val pkcs8 = cipher.doFinal(decode(storedCiphertext))
            val privateKey = try {
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
            } finally {
                pkcs8.fill(0)
            }
            return validate(Material(cert, privateKey)).also { cached = it }
        }

        val now = System.currentTimeMillis()
        val held = HeldCertificate.Builder()
            .commonName("Gamebooster ADB TLS")
            .rsa2048()
            .validityInterval(
                now - ONE_DAY_MS,
                now + CERT_LIFETIME_DAYS * ONE_DAY_MS,
            )
            .build()
        val cert = held.certificate
        val privateKey = held.keyPair.private
        val result = validate(Material(cert, privateKey))
        val encoded = privateKey.encoded
            ?: throw GeneralSecurityException("Generated software RSA key has no PKCS#8 encoding")
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
            cipher.updateAAD(aad)
            val encrypted = cipher.doFinal(encoded)
            if (!prefs.edit()
                    .putString("certificate", Base64.encodeToString(cert.encoded, Base64.NO_WRAP))
                    .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                    .putString("encrypted_pkcs8", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .commit()) {
                throw GeneralSecurityException("Portable ADB credential could not be saved")
            }
        } finally {
            encoded.fill(0)
        }
        cached = result
        return result
    }

    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(false)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    private fun decode(value: String): ByteArray =
        Base64.decode(value, Base64.NO_WRAP)

    private fun parseCertificate(bytes: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate

    private fun validate(material: Material): Material {
        val public = material.certificate.publicKey as? RSAPublicKey
            ?: throw GeneralSecurityException("Portable TLS key is not RSA")
        if (public.modulus.bitLength() < 2048) {
            throw GeneralSecurityException("Portable TLS key is too small")
        }
        val probe = "Gamebooster portable TLS key match".toByteArray(Charsets.US_ASCII)
        val signature = Signature.getInstance("SHA256withRSA")
            .apply { initSign(material.privateKey); update(probe) }.sign()
        try {
            val verified = Signature.getInstance("SHA256withRSA")
                .apply { initVerify(public); update(probe) }.verify(signature)
            if (!verified) throw GeneralSecurityException("Portable TLS key and certificate mismatch")
        } finally {
            signature.fill(0)
            probe.fill(0)
        }
        val now = System.currentTimeMillis()
        if (!portableAdbCertificateNeedsRenewal(material.certificate, now)) {
            material.certificate.checkValidity()
            return material
        }

        val refreshed = Material(
            issuePortableAdbCertificate(KeyPair(public, material.privateKey), now),
            material.privateKey,
        )
        refreshed.certificate.checkValidity()
        check(prefs.edit().putString(
            "certificate", Base64.encodeToString(refreshed.certificate.encoded, Base64.NO_WRAP),
        ).commit()) { "Could not persist renewed ADB TLS certificate" }
        return refreshed
    }
}
