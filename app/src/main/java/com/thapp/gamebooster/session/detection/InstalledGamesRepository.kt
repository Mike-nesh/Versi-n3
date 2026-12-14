package com.thapp.gamebooster.session.detection

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

class InstalledGamesRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun getVisibleGames(): List<InstalledGame> {
        val packageManager = context.packageManager

        val installedApplications = runCatching {
            packageManager.getInstalledApplications(
                0,
            )
        }.getOrDefault(emptyList())

        return installedApplications
            .asSequence()
            .filter { applicationInfo ->
                applicationInfo.packageName != context.packageName
            }
            .filter { applicationInfo ->
                isRecognizedGame(applicationInfo)
            }
            .map { applicationInfo ->
                toInstalledGame(packageManager, applicationInfo)
            }
            .distinctBy { game -> game.packageName }
            .sortedBy { game -> game.label.lowercase() }
            .toList()
    }

    fun findVisibleGame(
        packageName: String,
    ): InstalledGame? {
        if (packageName.isBlank() || packageName == context.packageName) {
            return null
        }

        val packageManager = context.packageManager
        val applicationInfo = runCatching {
            packageManager.getApplicationInfo(
                packageName,
                0,
            )
        }.getOrNull() ?: return null

        if (!isRecognizedGame(applicationInfo)) {
            return null
        }

        return toInstalledGame(packageManager, applicationInfo)
    }

    private fun isRecognizedGame(info: ApplicationInfo): Boolean {

        val category = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            info.category else null
        return GameCategoryCompat.isGame(Build.VERSION.SDK_INT, category, info.flags)
    }

    private fun toInstalledGame(
        packageManager: PackageManager,
        applicationInfo: ApplicationInfo,
    ): InstalledGame {
        val versionName = runCatching {
            packageManager.getPackageInfo(
                applicationInfo.packageName,
                0,
            ).versionName
        }.getOrNull()

        return InstalledGame(
            packageName = applicationInfo.packageName,
            label = runCatching {
                applicationInfo.loadLabel(packageManager).toString()
            }.getOrDefault(applicationInfo.packageName)
                .takeIf { it.isNotBlank() }
                ?: applicationInfo.packageName,
            versionName = versionName,
            isSystemApp = applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0,
        )
    }

    data class InstalledGame(
        val packageName: String,
        val label: String,
        val versionName: String?,
        val isSystemApp: Boolean,
    )
}
