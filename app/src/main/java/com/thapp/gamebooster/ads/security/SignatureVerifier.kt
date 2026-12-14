package com.thapp.gamebooster.ads.security

import com.thapp.gamebooster.R

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import com.thapp.gamebooster.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class SignatureVerificationResult(
    val hasValidSignature: Boolean,
    val isExpectedCertificate: Boolean,
    val isPackageIdentityIntact: Boolean,
    val sha256Fingerprint: String?,
    val hasMultipleSigners: Boolean,
    val details: String,
)

@Singleton
class SignatureVerifier @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val lock = Any()

    @Volatile
    private var cachedResult: SignatureVerificationResult? = null

    fun verify(forceRefresh: Boolean = false): SignatureVerificationResult {
        if (!forceRefresh) {
            cachedResult?.let { return it }
        }

        return synchronized(lock) {
            if (!forceRefresh) {
                cachedResult?.let { return@synchronized it }
            }
            val computed = evaluateSignature()
            cachedResult = computed
            computed
        }
    }

    private fun evaluateSignature(): SignatureVerificationResult {
        return runCatching {
            val currentPkg = context.packageName
            val expectedBasePkg = decodeObfuscated(EXPECTED_PACKAGE_B64)

            val packageInfo = getPackageInfoCompat(currentPkg)

            val installedVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }

            val versionMatches = installedVersionCode == BuildConfig.VERSION_CODE.toLong()
            val timestampsCoherent = packageInfo.firstInstallTime > 0L &&
                    packageInfo.lastUpdateTime >= packageInfo.firstInstallTime
            val pkgMatches = currentPkg == expectedBasePkg
            val identityIntact = pkgMatches && versionMatches && timestampsCoherent

            val (hasMultiple, primaryCertBytes) = extractSignatureBytes(packageInfo)
                ?: return SignatureVerificationResult(
                    hasValidSignature = false,
                    isExpectedCertificate = false,
                    isPackageIdentityIntact = identityIntact,
                    sha256Fingerprint = null,
                    hasMultipleSigners = false,
                    details = context.getString(R.string.device_message_no_valid_apk_signing_certificate_found_56),
                )

            val digest = MessageDigest.getInstance("SHA-256").digest(primaryCertBytes)
            val fingerprint = digest.joinToString(separator = ":") { byte -> "%02X".format(byte) }

            val configuredCertificate = BuildConfig.EXPECTED_RELEASE_SHA256
            val certMatches = ReleaseCertificatePolicy.matchesReleaseCertificate(fingerprint, configuredCertificate)

            val valid = fingerprint.isNotBlank() && !hasMultiple && certMatches && identityIntact

            val details = when {
                !identityIntact ->
                    context.getString(R.string
                        .device_message_package_identity_mismatch_pkg_1_s_versioncode_2_s_60, currentPkg,
                        (installedVersionCode).toString())
                hasMultiple ->
                    context.getString(R.string.device_message_multiple_unauthorized_apk_signers_detected_61)
                ReleaseCertificatePolicy.normalize(configuredCertificate) == null ->
                    context.getString(R.string.device_message_this_version_has_no_valid_official_sha_256_fingerprint_62)
                !certMatches ->
                    context.getString(R.string
                        .device_message_the_apk_sha_256_signature_differs_from_the_configured_o_63)
                else ->
                    context.getString(R.string
                        .device_message_apk_identity_and_sha_256_certificate_verified_1_s_64, fingerprint.take(23))
            }

            SignatureVerificationResult(
                hasValidSignature = valid,
                isExpectedCertificate = certMatches,
                isPackageIdentityIntact = identityIntact,
                sha256Fingerprint = fingerprint,
                hasMultipleSigners = hasMultiple,
                details = details,
            )
        }.getOrElse { throwable ->
            SignatureVerificationResult(
                hasValidSignature = false,
                isExpectedCertificate = false,
                isPackageIdentityIntact = false,
                sha256Fingerprint = null,
                hasMultipleSigners = false,
                details = context.getString(R.string.device_message_apk_signature_verification_failed_1_s_65,
                    throwable.message ?: context.getString(R.string.diagnostics_message_unknown_42)),
            )
        }
    }

    private fun getPackageInfoCompat(packageName: String): PackageInfo {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()),
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
    }

    private fun extractSignatureBytes(packageInfo: PackageInfo): Pair<Boolean, ByteArray>? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = packageInfo.signingInfo ?: return null
            val hasMultiple = signingInfo.hasMultipleSigners()

            val signatures = signingInfo.apkContentsSigners
            val primary = signatures?.firstOrNull()?.toByteArray() ?: return null
            hasMultiple to primary
        } else {
            @Suppress("DEPRECATION")
            val signatures = packageInfo.signatures ?: return null
            val primary = signatures.firstOrNull()?.toByteArray() ?: return null
            (signatures.size > 1) to primary
        }
    }

    private fun decodeObfuscated(encoded: String): String {
        return runCatching {
            String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault("com.thapp.gamebooster")
    }

    companion object {
        private const val EXPECTED_PACKAGE_B64 = "Y29tLnRoYXBwLmdhbWVib29zdGVy"

    }
}
