package com.thapp.gamebooster.ads.security

import com.thapp.gamebooster.R

import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class InstallerCheckResult(
    val installerPackageName: String?,
    val isPlayStoreInstalled: Boolean,
    val isKnownStoreInstalled: Boolean,
    val isTrustedForCurrentBuild: Boolean,
    val details: String,
)

@Singleton
class InstallerChecker @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun check(): InstallerCheckResult {
        val installer = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sourceInfo = context.packageManager.getInstallSourceInfo(context.packageName)
                sourceInfo.installingPackageName ?: sourceInfo.initiatingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        }.getOrNull()

        val fromPlayStore = isPlayStoreInstaller(installer)
        val fromAmazon = installer == AMAZON_STORE_PACKAGE
        val fromOemStore = installer in OEM_STORE_PACKAGES
        val knownStore = fromPlayStore || fromAmazon || fromOemStore
        val trusted = knownStore

        val details = when {
            fromPlayStore -> context.getString(R.string.device_message_installed_from_google_play_1_s_73, installer)
            fromAmazon -> context.getString(R.string.device_message_installed_from_amazon_appstore_1_s_74, installer)
            fromOemStore -> "${context.getString(R.string.settings_integrity_ok)} ($installer)"
            else -> context.getString(R.string.device_message_manual_installation_detected_1_s_76, installer ?:
                context.getString(R.string.diagnostics_message_unknown_42)) +
                    context.getString(R.string
                        .device_message_access_is_allowed_when_the_original_apk_signature_is_va_77)
        }

        return InstallerCheckResult(
            installerPackageName = installer,
            isPlayStoreInstalled = fromPlayStore,
            isKnownStoreInstalled = knownStore,
            isTrustedForCurrentBuild = trusted,
            details = details,
        )
    }

    companion object {
        const val PLAY_STORE_PACKAGE = "com.android.vending"
        internal fun isPlayStoreInstaller(installer: String?): Boolean = installer == PLAY_STORE_PACKAGE
        const val AMAZON_STORE_PACKAGE = "com.amazon.venezia"
        private val OEM_STORE_PACKAGES = setOf(
            "com.sec.android.app.samsungapps",
            "com.huawei.appmarket",
            "com.xiaomi.market",
            "com.xiaomi.mipicks",
            "com.heytap.market",
            "com.oppo.market",
            "com.vivo.appstore",
        )
    }
}
