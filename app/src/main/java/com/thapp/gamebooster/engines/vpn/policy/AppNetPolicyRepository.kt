package com.thapp.gamebooster.engines.vpn.policy

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.thapp.gamebooster.core.net.AppNetPolicy
import com.thapp.gamebooster.core.net.AppNetRule
import com.thapp.gamebooster.core.net.ThrottlePreset
import com.thapp.gamebooster.core.net.VpnBlockScopePolicy
import com.thapp.gamebooster.core.net.VpnFlowAdmission
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.session.profile.GameProfileRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.networkRuleStore by preferencesDataStore(
    name = "gamebooster_network_rules_v1",
)

data class VisibleNetworkApplication(
    val packageName: String,
    val label: String,
    val systemApp: Boolean,
    val blockEligible: Boolean,
    val sharedUidPackageCount: Int = 1,
)

@Singleton
@Suppress("UnusedPrivateProperty")
class AppNetPolicyRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val neverOptimize: NeverOptimizeList,
    private val gameProfiles: GameProfileRepository,
) {
    private val key = stringPreferencesKey("network_rules_json_v1")
    private val mutationRevision = AtomicLong(0)

    fun currentMutationRevision(): Long = mutationRevision.get()

    val rules: Flow<Map<String, AppNetRule>> =
        context.networkRuleStore.data.map { preferences ->
            preferences[key]?.let(::decode) ?: legacyRules()
        }

    suspend fun readAppNetRules(): Map<String, AppNetRule> {
        context.networkRuleStore.edit { preferences ->
            if (preferences[key] == null) {
                preferences[key] = encode(legacyRules())
            }
        }
        return rules.first()
    }

    suspend fun setRule(rule: AppNetRule) {
        require(rule.packageName != context.packageName)
        if (rule.policy != AppNetPolicy.BYPASS) {
            require(isCaptureEligible(rule.packageName)) {
                "The selected application is not eligible for VPN capture."
            }
        }
        context.networkRuleStore.edit { preferences ->
            val existing = preferences[key]?.let(::decode) ?: legacyRules()
            val next = existing + (rule.packageName to rule)
            preferences[key] = encode(next)
            mutationRevision.incrementAndGet()
        }
    }

    suspend fun removeRule(packageName: String) {
        require(AppNetRule.isValidPackage(packageName) && packageName != context.packageName)
        context.networkRuleStore.edit { preferences ->
            val existing = preferences[key]?.let(::decode) ?: legacyRules()
            if (packageName in existing) {
                preferences[key] = encode(existing - packageName)
                mutationRevision.incrementAndGet()
            }
        }
    }

    suspend fun resetPackagesToBypass(packages: Set<String>) {
        if (packages.isEmpty()) return
        require(packages.all { AppNetRule.isValidPackage(it) && it != context.packageName })
        context.networkRuleStore.edit { preferences ->
            val previous = preferences[key]?.let(::decode) ?: legacyRules()
            val updated = previous.toMutableMap()
            var changed = false
            for (pkg in packages) {
                if (updated.remove(pkg) != null) changed = true
            }
            if (changed) {
                preferences[key] = encode(updated)
                mutationRevision.incrementAndGet()
            }
        }
    }

    suspend fun pruneOrphanedRules(): Int {
        var removed = 0
        context.networkRuleStore.edit { preferences ->
            val previous = preferences[key]?.let(::decode) ?: legacyRules()
            val filtered = previous.filter { (pkg, rule) ->
                if (rule.policy == AppNetPolicy.BYPASS) {
                    true
                } else {
                    val keep = pkg != context.packageName && isCaptureEligible(pkg)
                    if (!keep) removed++
                    keep
                }
            }
            if (removed > 0) {
                preferences[key] = encode(filtered)
                mutationRevision.incrementAndGet()
            }
        }
        return removed
    }

    suspend fun setPoliciesForPackages(
        packages: Set<String>,
        policy: AppNetPolicy,
    ) {
        if (policy == AppNetPolicy.BYPASS) {
            resetPackagesToBypass(packages)
            return
        }
        require(
            packages.all { pkg ->
                AppNetRule.isValidPackage(pkg) &&
                    pkg != context.packageName &&
                    isCaptureEligible(pkg)
            },
        )
        context.networkRuleStore.edit { preferences ->
            val previous = preferences[key]?.let(::decode) ?: legacyRules()
            val updated = previous.toMutableMap()
            for (pkg in packages) {
                val prior = previous[pkg]
                updated[pkg] = AppNetRule(
                    packageName = pkg,
                    policy = policy,
                    preset = prior?.preset ?: ThrottlePreset.KB64,
                    customBytesPerSecond = prior?.customBytesPerSecond,
                )
            }
            preferences[key] = encode(updated)
            mutationRevision.incrementAndGet()
        }
    }

    suspend fun setBlockedPackages(packages: Set<String>) {
        require(
            packages.all { pkg ->
                AppNetRule.isValidPackage(pkg) &&
                    pkg != context.packageName &&
                    isCaptureEligible(pkg)
            },
        )
        context.networkRuleStore.edit { preferences ->
            val current = preferences[key]?.let(::decode) ?: legacyRules()
            val preserved = current.filterValues { it.policy != AppNetPolicy.BLOCK }
            val updated = preserved + packages.associateWith {
                AppNetRule(it, AppNetPolicy.BLOCK)
            }
            preferences[key] = encode(updated)
            mutationRevision.incrementAndGet()
        }
    }

    suspend fun blockedPackages(): Set<String> =
        readAppNetRules().values.filter { it.policy == AppNetPolicy.BLOCK }
            .mapTo(linkedSetOf()) { it.packageName }

    fun isCaptureEligible(packageName: String): Boolean {
        if (!AppNetRule.isValidPackage(packageName) || packageName == context.packageName) {
            return false
        }
        val pm = context.packageManager
        val info = try {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(packageName, 0)
        } catch (_: Exception) {
            return false
        }
        val systemOrUpdatedSystem = info.flags and
            (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        val owners = runCatching { pm.getPackagesForUid(info.uid)?.toSet() }.getOrNull()
        val internetGranted = pm.checkPermission(Manifest.permission.INTERNET, packageName) ==
            PackageManager.PERMISSION_GRANTED
        return VpnBlockScopePolicy.isEligible(
            packageName = packageName,
            uid = info.uid,
            systemOrUpdatedSystem = systemOrUpdatedSystem,
            internetGranted = internetGranted,
            packagesForUid = owners,
        )
    }

    fun visibleInternetApplications(): List<VisibleNetworkApplication> {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val apps = runCatching {
            pm.getInstalledApplications(0)
        }.getOrDefault(emptyList())
        return apps.asSequence()
            .filter { it.packageName != context.packageName }
            .mapNotNull { app ->
                val isServiceUid = app.uid < VpnFlowAdmission.FIRST_APPLICATION_UID
                val internetGranted = pm.checkPermission(Manifest.permission.INTERNET, app.packageName) ==
                    PackageManager.PERMISSION_GRANTED
                if (!internetGranted && !isServiceUid) return@mapNotNull null
                val systemOrUpdatedSystem = app.flags and
                    (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                val owners = runCatching { pm.getPackagesForUid(app.uid)?.toSet() }.getOrNull()
                VisibleNetworkApplication(
                    packageName = app.packageName,
                    label = runCatching { app.loadLabel(pm).toString() }
                        .getOrDefault(app.packageName)
                        .ifBlank { app.packageName },
                    systemApp = systemOrUpdatedSystem || isServiceUid,
                    blockEligible = VpnBlockScopePolicy.isEligible(
                        packageName = app.packageName,
                        uid = app.uid,
                        systemOrUpdatedSystem = systemOrUpdatedSystem,
                        internetGranted = internetGranted,
                        packagesForUid = owners,
                    ),
                    sharedUidPackageCount = owners?.size?.coerceAtLeast(1) ?: 1,
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    private fun legacyRules(): Map<String, AppNetRule> {
        val legacy = context.getSharedPreferences("gb_vpn_blocker", Context.MODE_PRIVATE)
            .getStringSet("blocked_pkgs", emptySet())
            .orEmpty()
        return legacy.asSequence()
            .filter {
                AppNetRule.isValidPackage(it) &&
                    it != context.packageName
            }
            .associateWith { AppNetRule(it, AppNetPolicy.BLOCK) }
    }

    private fun encode(rules: Map<String, AppNetRule>): String {
        val array = JSONArray()
        rules.toSortedMap().values.forEach { rule ->
            array.put(
                JSONObject()
                    .put("package", rule.packageName)
                    .put("policy", rule.policy.name)
                    .put("preset", rule.preset.name)
                    .put("custom", rule.customBytesPerSecond ?: JSONObject.NULL),
            )
        }
        return JSONObject().put("version", 1).put("rules", array).toString().also {
            require(it.length <= MAX_SERIALIZED_CHARS)
        }
    }

    private fun decode(raw: String): Map<String, AppNetRule> {
        require(raw.length in 2..MAX_SERIALIZED_CHARS)
        val json = JSONObject(raw)
        require(json.getInt("version") == 1)
        val data = json.getJSONArray("rules")
        val result = LinkedHashMap<String, AppNetRule>(data.length())
        for (i in 0 until data.length()) {
            val item = data.getJSONObject(i)
            val pkg = item.getString("package")
            val value = AppNetRule(
                packageName = pkg,
                policy = AppNetPolicy.valueOf(item.getString("policy")),
                preset = ThrottlePreset.valueOf(item.getString("preset")),
                customBytesPerSecond = if (item.isNull("custom")) null else item.getInt("custom"),
            )
            require(result.put(pkg, value) == null) {
                "Duplicated network policy entry"
            }
        }
        return result
    }

    private companion object {

        const val MAX_SERIALIZED_CHARS = 16 * 1024 * 1024
    }
}
