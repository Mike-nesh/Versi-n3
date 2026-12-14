package com.thapp.gamebooster.engines.whitelist

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@android.annotation.SuppressLint("UseKtx")
class NeverOptimizeList @Inject constructor(
    @ApplicationContext private val context: Context?,
) {

    constructor() : this(context = null)

    private val lock = Any()

    private val preferences: SharedPreferences? by lazy {
        context?.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE)
    }

    private val userWhitelistedPackages: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply {
        val stored = preferences?.getStringSet(KEY_USER_WHITELIST, emptySet()).orEmpty()
        addAll(stored.map { it.trim() }.filter { it.isNotBlank() })
    }

    fun isExempt(packageName: String): Boolean {
        val normalized = packageName.trim()
        if (normalized.isBlank()) return true
        if (normalized == context?.packageName) return true
        if (normalized in CRITICAL_SYSTEM_PACKAGES) return true
        if (CRITICAL_PREFIXES.any { prefix -> normalized.startsWith(prefix) }) return true
        return normalized in userWhitelistedPackages
    }

    fun getUserWhitelistedPackages(): Set<String> {
        return userWhitelistedPackages.toSet()
    }

    fun updateAndVerify(packageName: String, add: Boolean): Boolean = synchronized(lock) {
        require(PACKAGE_NAME_REGEX.matches(packageName))
        val before = userWhitelistedPackages.toSet()
        if (add) userWhitelistedPackages.add(packageName) else userWhitelistedPackages.remove(packageName)
        val after = userWhitelistedPackages.toSet()
        val saved = preferences?.edit()?.putStringSet(KEY_USER_WHITELIST, after)?.commit() == true &&
            preferences?.getStringSet(KEY_USER_WHITELIST, emptySet()) == after
        if (!saved) { userWhitelistedPackages.clear(); userWhitelistedPackages.addAll(before) }
        saved
    }

    fun getSystemExemptPackages(): Set<String> {
        return CRITICAL_SYSTEM_PACKAGES
    }

    fun isAddable(packageName: String): Boolean =
        PACKAGE_NAME_REGEX.matches(packageName) && !isExempt(packageName)

    fun clearUserWhitelist(): Boolean = synchronized(lock) {
        val before = userWhitelistedPackages.toSet()
        userWhitelistedPackages.clear()
        val saved = preferences?.edit()?.putStringSet(KEY_USER_WHITELIST, emptySet())?.commit() == true &&
            preferences?.getStringSet(KEY_USER_WHITELIST, emptySet()).orEmpty().isEmpty()
        if (!saved) userWhitelistedPackages.addAll(before)
        saved
    }

    companion object {
        private const val PREFS_FILE_NAME = "gb_user_whitelist_prefs"
        private const val KEY_USER_WHITELIST = "user_whitelisted_packages"
        private val PACKAGE_NAME_REGEX = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

        private val CRITICAL_PREFIXES: List<String> = listOf(
            "com.android.systemui",
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.incallui",
            "com.google.android.dialer",
            "com.google.android.ims",
            "com.google.android.inputmethod",
            "com.samsung.android.incallui",
            "com.samsung.android.honeyboard",
            "com.topjohnwu.magisk",
            "me.weishu.kernelsu",
            "me.bmax.apatch",
        )

        val CRITICAL_SYSTEM_PACKAGES: Set<String> = setOf(
            "android",
            "com.thapp.gamebooster",
            "com.thapp.gamebooster.debug",
            "com.android.systemui",
            "com.android.phone",
            "com.android.settings",
            "com.android.shell",
            "com.android.nfc",
            "com.android.bluetooth",
            "com.android.providers.settings",
            "com.android.providers.media",
            "com.android.providers.downloads",
            "com.android.inputmethod.latin",
            "com.google.android.inputmethod.latin",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.android.vending",
        )
    }
}
