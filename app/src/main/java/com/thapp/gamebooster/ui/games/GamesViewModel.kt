package com.thapp.gamebooster.ui.games
import com.thapp.gamebooster.R

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.session.GameSessionManager
import com.thapp.gamebooster.session.SessionState
import com.thapp.gamebooster.session.detection.InstalledGamesRepository
import com.thapp.gamebooster.session.detection.MultiProfileScanner
import com.thapp.gamebooster.session.detection.UsageStatsReader
import com.thapp.gamebooster.ui.profiles.ActiveProfileBus
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.thapp.gamebooster.session.SessionCoordinator
import com.thapp.gamebooster.session.profile.GameProfileRepository

@HiltViewModel
@Suppress("LongParameterList")
class GamesViewModel @Inject constructor(
    @ApplicationContext internal val context: Context,
    internal val coordinator: SessionCoordinator,
    internal val tuning: com.thapp.gamebooster.engines.session.SessionTuningEngine,
    internal val usageStatsReader: UsageStatsReader,
    internal val gameSessionManager: GameSessionManager,
    internal val dispatcherProvider: DispatcherProvider,
    internal val neverOptimize: NeverOptimizeList,
    internal val installedGames: InstalledGamesRepository,
    internal val profileScanner: MultiProfileScanner,
    internal val profileRepository: GameProfileRepository,
) : MviViewModel<GamesContract.State, GamesContract.Intent, GamesContract.Effect>(
    initialState = GamesContract.State(),
) {

    internal val prefs by lazy {
        context.getSharedPreferences(PREFS_MANUAL_GAMES, Context.MODE_PRIVATE)
    }

    init {
        observeActiveSession()
        observeProfiles()
        observeForegroundGame()
        refreshNeverOptimize()
        loadGames()
    }

    override fun onIntent(intent: GamesContract.Intent) {
        when (intent) {
            GamesContract.Intent.Refresh -> {
                refreshNeverOptimize()
                loadGames()
            }
            is GamesContract.Intent.UpdateSearchQuery -> {
                setState { copy(searchQuery = intent.query) }
                applyFilters()
            }
            GamesContract.Intent.OpenAddHiddenAppDialog -> {
                setState {
                    copy(
                        showAddHiddenAppDialog = true,
                        hiddenAppSearchQuery = "",
                        customPackageInput = "",
                    )
                }
                applyFilters()
            }
            GamesContract.Intent.DismissAddHiddenAppDialog -> {
                setState { copy(showAddHiddenAppDialog = false) }
            }
            is GamesContract.Intent.UpdateHiddenAppSearchQuery -> {
                setState { copy(hiddenAppSearchQuery = intent.query) }
                applyFilters()
            }
            is GamesContract.Intent.UpdateCustomPackageInput -> {
                setState { copy(customPackageInput = intent.packageName) }
            }
            is GamesContract.Intent.AddHiddenAppPackage -> addHiddenAppManually(intent.packageName)
            is GamesContract.Intent.RemoveManualGamePackage -> removeManualGame(intent.packageName)
            is GamesContract.Intent.StartSessionAndLaunch -> startSessionAndLaunch(intent.game)
            GamesContract.Intent.StopActiveSession -> stopActiveSession()
            is GamesContract.Intent.SetNeverOptimize -> setNeverOptimize(intent.packageName, intent.enabled)
            is GamesContract.Intent.OpenGame -> emitEffect(GamesContract.Effect.LaunchGamePackage(intent.packageName))
            is GamesContract.Intent.GameLaunchFailed -> reportLaunchFailure(intent.packageName)
            is GamesContract.Intent.RequestDeleteProfile -> requestDeleteProfile(intent.game)
            GamesContract.Intent.ConfirmDeleteProfile -> confirmDeleteProfile()
            GamesContract.Intent.DismissDeleteProfile -> setState { copy(deleteProfileTarget = null) }
        }
    }

    internal fun refreshNeverOptimize() {
        val packages = neverOptimize.getUserWhitelistedPackages()
        setState { copy(neverOptimizePackages = packages) }
    }

    internal fun setNeverOptimize(packageName: String, enabled: Boolean) {
        viewModelScope.launch(dispatcherProvider.io) {
            val saved = runCatching { neverOptimize.updateAndVerify(packageName, enabled) }.getOrDefault(false)
            if (saved) {
                refreshNeverOptimize()
            } else {
                setState { copy(statusMessage = context.getString(R.string.games_never_optimize_failed)) }
            }
        }
    }

    internal fun observeActiveSession() {
        viewModelScope.launch(dispatcherProvider.io) {
            gameSessionManager.sessionState.collectLatest { session ->
                val activePkg = (session as? SessionState.Active)?.packageName
                setState { copy(activeSessionPackage = activePkg) }
            }
        }
    }

    internal fun observeProfiles() {
        viewModelScope.launch(dispatcherProvider.io) {
            profileRepository.profiles.collectLatest { profiles ->
                setState { copy(profilePackages = profiles.map { it.packageName }.toSet()) }
            }
        }
    }

    internal fun observeForegroundGame() {
        viewModelScope.launch(dispatcherProvider.io) {
            uiSubscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                while (visible && isActive) {
                    refreshForegroundGame()
                    detectNewlyInstalledGame()
                    delay(FOREGROUND_POLL_MILLIS)
                }
            }
        }
    }

    internal fun refreshForegroundGame() {
        val foreground = (usageStatsReader.readForegroundPackage() as? UsageStatsReader.ForegroundAppResult.Found)
            ?.packageName
        val game = foreground?.takeIf { pkg ->
            currentState.allApps.any { it.packageName == pkg && it.isCategorizedAsGame }
        }
        if (game != currentState.foregroundGamePackage) setState { copy(foregroundGamePackage = game) }
    }

    private fun detectNewlyInstalledGame() {
        if (currentState.isLoading) return
        val foreground = (usageStatsReader.readForegroundPackage() as? UsageStatsReader.ForegroundAppResult.Found)
            ?.packageName ?: return
        if (currentState.allApps.any { it.packageName == foreground }) return
        if (context.packageManager.getLaunchIntentForPackage(foreground) == null) return
        if (installedGames.findVisibleGame(foreground) != null) loadGames()
    }

    internal fun reportLaunchFailure(packageName: String) {
        val label = currentState.allApps.firstOrNull { it.packageName == packageName }?.label ?: packageName
        setState { copy(statusMessage = context.getString(R.string.games_open_failed, label)) }
    }

    internal fun requestDeleteProfile(game: InstalledGame) {
        if (isSessionBusy(game.packageName)) {
            setState { copy(statusMessage = context.getString(R.string.games_delete_profile_busy, game.label)) }
            return
        }
        setState { copy(deleteProfileTarget = game) }
    }

    internal fun confirmDeleteProfile() {
        val game = currentState.deleteProfileTarget ?: return
        setState { copy(deleteProfileTarget = null) }
        viewModelScope.launch(dispatcherProvider.io) {
            val message = when {
                isSessionBusy(game.packageName) -> context.getString(R.string.games_delete_profile_busy, game.label)
                ActiveProfileBus.removeProfile(game.packageName) ->
                    context.getString(R.string.games_profile_deleted, game.label)
                else -> context.getString(R.string.games_delete_profile_failed, game.label)
            }
            setState { copy(statusMessage = message) }
        }
    }

    private fun isSessionBusy(packageName: String): Boolean =
        when (val session = gameSessionManager.sessionState.value) {
            is SessionState.Active -> session.packageName == packageName
            is SessionState.Ending -> session.packageName == packageName
            SessionState.Idle -> false
        }

    internal fun addHiddenAppManually(rawPackageName: String) {
        val cleanPkg = rawPackageName.trim()
        if (!com.thapp.gamebooster.core.command.PackageNames.valid(cleanPkg) ||
            cleanPkg == context.packageName || context.packageManager.getLaunchIntentForPackage(cleanPkg) == null) {
            setState { copy(statusMessage = context.getString(R.string
                .library_message_no_installed_launchable_app_was_found_for_that_package_0)) }
            return
        }

        val updated = readManualGamePackages() + cleanPkg
        saveManualGamePackages(updated)

        setState {
            copy(
                showAddHiddenAppDialog = false,
                customPackageInput = "",
                statusMessage = context.getString(R.string
                    .library_message_game_app_1_s_added_manually_to_your_library_1, cleanPkg),
            )
        }
        loadGames()
    }

    internal fun removeManualGame(packageName: String) {
        val updated = readManualGamePackages() - packageName.trim()
        saveManualGamePackages(updated)
        setState {
            copy(statusMessage = context.getString(R.string
                .library_message_app_1_s_removed_from_the_manual_list_2, packageName))
        }
        loadGames()
    }

    internal fun applyFilters() {
        val snapshot = currentState
        val query = snapshot.searchQuery.trim().lowercase()
        val hiddenQuery = snapshot.hiddenAppSearchQuery.trim().lowercase()

        val gamesOnly = snapshot.allApps.filter { app ->
            app.isCategorizedAsGame && (
                    query.isBlank() ||
                            app.label.lowercase().contains(query) ||
                            app.packageName.lowercase().contains(query)
                    )
        }

        val hiddenCandidates = snapshot.allApps.filter { app ->
            !app.isCategorizedAsGame && (
                    hiddenQuery.isBlank() ||
                            app.label.lowercase().contains(hiddenQuery) ||
                            app.packageName.lowercase().contains(hiddenQuery)
                    )
        }

        setState {
            copy(
                displayedGames = gamesOnly,
                hiddenNonGameApps = hiddenCandidates,
            )
        }
    }

    suspend fun selectForBoost(packageName: String, label: String): Boolean = withContext(dispatcherProvider.io) {
        when (val result = ActiveProfileBus.selectPackage(packageName, label)) {
            GameProfileRepository.ProfileSaveResult.NotInitialized -> {
                setState { copy(statusMessage = context.getString(R.string.profiles_not_ready)) }; false
            }
            is GameProfileRepository.ProfileSaveResult.Saved -> true
            is GameProfileRepository.ProfileSaveResult.Invalid -> {
                setState { copy(statusMessage = result.reason) }; false
            }
            is GameProfileRepository.ProfileSaveResult.Failed -> {
                setState { copy(statusMessage = result.reason) }; false
            }
        }
    }

    internal fun startSessionAndLaunch(game: InstalledGame) {
        if (currentState.isLoading) return
        setState { copy(isLoading = true) }
        viewModelScope.launch(dispatcherProvider.io) {
            try {
                val launch = context.packageManager.getLaunchIntentForPackage(game.packageName)
                    ?: error(context.getString(R.string
                        .library_message_the_game_is_no_longer_installed_or_cannot_be_opened_4))
                if (neverOptimize.isExempt(game.packageName)) {
                    withContext(dispatcherProvider.main) {
                        context.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    setState { copy(statusMessage = context.getString(R.string.games_launched_plain)) }
                    return@launch
                }
                check(usageStatsReader.hasUsageAccess()) { context.getString(R.string
                    .library_message_grant_usage_access_in_permissions_to_start_a_recoverabl_3) }
                if (!selectForBoost(game.packageName, game.label)) return@launch
                coordinator.runSession(game.packageName, game.label) {
                    tuning.beginProfile(game.packageName)
                    withContext(dispatcherProvider.main) {
                        context.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                setState { copy(activeSessionPackage = game.packageName, statusMessage = context.getString(R
                    .string.library_message_game_opened_review_confirmed_settings_on_home_5)) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setState { copy(statusMessage = error.message ?: context.getString(R.string
                    .library_message_could_not_open_the_game_session_restoration_was_attempt_6)) }
            } finally { setState { copy(isLoading = false) } }
        }
    }

    internal fun stopActiveSession() {
        val generation = coordinator.generation.value
        viewModelScope.launch(dispatcherProvider.io) {
            coordinator.finish(generation)
            setState { copy(statusMessage = context.getString(R.string
                .library_message_session_ended_check_recovery_on_home_if_settings_remain_7)) }
        }
    }

    internal companion object {
        const val PREFS_MANUAL_GAMES = "gb_manual_hidden_games"
        const val KEY_MANUAL_PACKAGES = "manual_game_packages"
        const val FOREGROUND_POLL_MILLIS = 5_000L
    }
}
