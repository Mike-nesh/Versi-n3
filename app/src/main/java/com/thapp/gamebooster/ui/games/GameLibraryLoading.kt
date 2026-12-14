package com.thapp.gamebooster.ui.games
import com.thapp.gamebooster.R

import android.content.pm.ApplicationInfo
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.thapp.gamebooster.ui.games.GamesViewModel.Companion.KEY_MANUAL_PACKAGES
import androidx.core.content.edit

internal fun GamesViewModel.readManualGamePackages(): Set<String> {
    return prefs.getStringSet(KEY_MANUAL_PACKAGES, emptySet())
        .orEmpty()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .toSet()
}

internal fun GamesViewModel.saveManualGamePackages(packages: Set<String>) {
    prefs.edit { putStringSet(KEY_MANUAL_PACKAGES, packages) }
}

internal fun GamesViewModel.loadGames() {
    viewModelScope.launch(dispatcherProvider.io) {
        setState {
            copy(
                isLoading = true,
                statusMessage = context.getString(R.string.library_message_scanning_game_library_8),
            )
        }
        val manualPackages = readManualGamePackages()
        val visibleGames = installedGames.getVisibleGames().map { it.packageName }.toSet()
        val mappedApps = queryInstalledGames(manualPackages, visibleGames)
        val existingPackages = mappedApps.map { it.packageName }.toSet()
        val extraUnlistedManual = queryExtraManualGames(manualPackages, existingPackages)
        val allCombined = (mappedApps + extraUnlistedManual).sortedBy { it.label.lowercase() }

        setState {
            copy(
                isLoading = false,
                hasUsageStatsPermission = usageStatsReader.hasUsageAccess(),
                profileScope = profileScanner.currentScope(),
                allApps = allCombined,
                statusMessage = allCombined.count { it.isCategorizedAsGame }.let { count ->
                    context.resources.getQuantityString(R.plurals.library_games_ready, count, count)
                },
            )
        }
        applyFilters()
        refreshForegroundGame()
    }
}

private fun GamesViewModel.queryInstalledGames(
    manualPackages: Set<String>,
    visibleGames: Set<String>,
): List<InstalledGame> {
    val pm = context.packageManager
    val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
    return installed
        .asSequence()
        .filter { it.packageName != context.packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
        .filter { isEligibleGameCandidate(it, manualPackages, visibleGames) }
        .map { toInstalledGame(it, manualPackages, visibleGames) }
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase() }
        .toList()
}

private fun isEligibleGameCandidate(
    appInfo: ApplicationInfo,
    manualPackages: Set<String>,
    visibleGames: Set<String>,
): Boolean {
    val isUserApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0
    return isUserApp || appInfo.packageName in visibleGames || appInfo.packageName in manualPackages
}

private fun GamesViewModel.toInstalledGame(
    appInfo: ApplicationInfo,
    manualPackages: Set<String>,
    visibleGames: Set<String>,
): InstalledGame {
    val pm = context.packageManager
    val isNativeGame = appInfo.packageName in visibleGames
    val isManual = appInfo.packageName in manualPackages
    val rawLabel = runCatching { appInfo.loadLabel(pm).toString() }.getOrDefault(appInfo.packageName)
    return InstalledGame(
        packageName = appInfo.packageName,
        label = rawLabel.ifBlank { appInfo.packageName },
        uid = appInfo.uid,
        isCategorizedAsGame = isNativeGame || isManual,
        isManuallyAdded = isManual,
        categoryLabel = when {
            isNativeGame -> context.getString(R.string.library_message_categorized_as_game_9)
            isManual -> context.getString(R.string.library_message_added_manually_10)
            else -> context.getString(R.string.library_message_hidden_app_11)
        },
        targetSdk = appInfo.targetSdkVersion,
    )
}

private fun GamesViewModel.queryExtraManualGames(
    manualPackages: Set<String>,
    existingPackages: Set<String>,
): List<InstalledGame> {
    val pm = context.packageManager
    return manualPackages
        .filter { it !in existingPackages }
        .mapNotNull { pkg ->
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null
            if (pm.getLaunchIntentForPackage(pkg) == null) return@mapNotNull null
            val label = runCatching { info.loadLabel(pm).toString() }.getOrNull()
                ?: pkg.substringAfterLast(".")
            InstalledGame(
                packageName = pkg,
                label = label,
                uid = info.uid,
                isCategorizedAsGame = true,
                isManuallyAdded = true,
                categoryLabel = context.getString(R.string.library_message_hidden_package_12),
                targetSdk = info.targetSdkVersion,
            )
        }
}
