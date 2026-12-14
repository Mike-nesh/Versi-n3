package com.thapp.gamebooster.privileged.adb

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import javax.inject.Inject
import javax.inject.Singleton
import javax.security.auth.x500.X500Principal

@Singleton
class AdbRsaIdentity @Inject constructor() {
    private val alias = "gb_adb_host_rsa_2048_v1"
    private fun store(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    private fun ready(): KeyStore {
        val ks = store()
        if (!ks.containsAlias(alias)) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA1)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .setCertificateSubject(X500Principal("CN=Gamebooster ADB Host"))
                .setCertificateSerialNumber(BigInteger.ONE)
                .setUserAuthenticationRequired(false)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
                .apply { initialize(spec) }.generateKeyPair()
        }
        return ks
    }

    fun publicKeyText(): ByteArray {
        val pub = requireNotNull(ready().getCertificate(alias)?.publicKey) as RSAPublicKey
        return (AdbPublicKeyCodec.encode(pub) + "\u0000").toByteArray(Charsets.UTF_8)
    }

    fun signAdbAuthToken(token: ByteArray): ByteArray {
        require(token.size == 20)
        val key = requireNotNull(ready().getKey(alias, null)) as PrivateKey

        val prefix = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )
        val data = prefix + token
        return Signature.getInstance("NONEwithRSA").run {
            initSign(key)
            update(data)
            sign()
        }
    }
}
