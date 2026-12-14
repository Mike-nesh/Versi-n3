package com.thapp.gamebooster.ui.games

import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState
import com.thapp.gamebooster.session.detection.MultiProfileScanner

data class InstalledGame(
    val packageName: String,
    val label: String,
    val uid: Int,
    val isCategorizedAsGame: Boolean,
    val isManuallyAdded: Boolean = false,
    val categoryLabel: String,
    val targetSdk: Int,
)

object GamesContract {

    data class State(
        val isLoading: Boolean = true,
        val searchQuery: String = "",
        val showAddHiddenAppDialog: Boolean = false,
        val hiddenAppSearchQuery: String = "",
        val customPackageInput: String = "",
        val hasUsageStatsPermission: Boolean = false,
        val foregroundGamePackage: String? = null,
        val allApps: List<InstalledGame> = emptyList(),
        val displayedGames: List<InstalledGame> = emptyList(),
        val hiddenNonGameApps: List<InstalledGame> = emptyList(),
        val activeSessionPackage: String? = null,
        val neverOptimizePackages: Set<String> = emptySet(),
        val profilePackages: Set<String> = emptySet(),
        val profileScope: MultiProfileScanner.ProfileScanResult? = null,
        val deleteProfileTarget: InstalledGame? = null,
        val statusMessage: String? = null,
    ) : UiState

    sealed interface Intent : UiIntent {
        data object Refresh : Intent
        data class UpdateSearchQuery(val query: String) : Intent
        data object OpenAddHiddenAppDialog : Intent
        data object DismissAddHiddenAppDialog : Intent
        data class UpdateHiddenAppSearchQuery(val query: String) : Intent
        data class UpdateCustomPackageInput(val packageName: String) : Intent
        data class AddHiddenAppPackage(val packageName: String) : Intent
        data class RemoveManualGamePackage(val packageName: String) : Intent
        data class StartSessionAndLaunch(val game: InstalledGame) : Intent
        data object StopActiveSession : Intent
        data class SetNeverOptimize(val packageName: String, val enabled: Boolean) : Intent
        data class OpenGame(val packageName: String) : Intent
        data class GameLaunchFailed(val packageName: String) : Intent
        data class RequestDeleteProfile(val game: InstalledGame) : Intent
        data object ConfirmDeleteProfile : Intent
        data object DismissDeleteProfile : Intent
    }

    sealed interface Effect : UiEffect {
        data class LaunchGamePackage(val packageName: String) : Effect
    }
}
