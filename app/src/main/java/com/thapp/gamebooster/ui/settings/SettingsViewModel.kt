@file:Suppress("TooGenericExceptionCaught", "SwallowedException")

package com.thapp.gamebooster.ui.settings

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.catch
import com.thapp.gamebooster.engines.dnd.DndEngine
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.viewModelScope
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ads.AdsManager
import com.thapp.gamebooster.ads.ConsentManager
import com.thapp.gamebooster.ads.LanguageAdResult
import com.thapp.gamebooster.ads.security.InstallerChecker
import com.thapp.gamebooster.ads.vip.VipManager
import com.thapp.gamebooster.compat.engine.CompatibilityEngine
import com.thapp.gamebooster.compat.report.CompatibilityReportExporter
import com.thapp.gamebooster.core.dispatchers.DispatcherProvider
import com.thapp.gamebooster.core.mvi.MviViewModel
import com.thapp.gamebooster.infrastructure.persistence.normal.NormalPreferencesStore
import com.thapp.gamebooster.engines.guard.PostOptimizeGuard
import com.thapp.gamebooster.engines.recording.RecordingGuard
import com.thapp.gamebooster.engines.thermal.ThermalEngine
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.legal.LegalConsentRepository
import com.thapp.gamebooster.monitor.overlay.OverlayConfigStore
import com.thapp.gamebooster.monitor.overlay.OverlayCorner
import com.thapp.gamebooster.monitor.overlay.OverlayPermissionHelper
import com.thapp.gamebooster.monitor.overlay.OverlayService
import com.thapp.gamebooster.privileged.AuthorizationChannelPolicy.PreferredChannel
import com.thapp.gamebooster.privileged.AuthorizationManager
import com.thapp.gamebooster.session.SessionCoordinator
import com.thapp.gamebooster.session.reminders.BreakReminderEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
@Suppress("LongParameterList", "TooManyFunctions")
class SettingsViewModel @Inject constructor(
    private val authorization: AuthorizationManager,
    private val vipManager: VipManager,
    private val adsManager: AdsManager,
    private val consentManager: ConsentManager,
    private val postOptimizeGuard: PostOptimizeGuard,
    private val thermalEngine: ThermalEngine,
    private val recordingGuard: RecordingGuard,
    private val coordinator: SessionCoordinator,
    private val neverOptimizeList: NeverOptimizeList,
    private val breakReminderEngine: BreakReminderEngine,
    private val preferences: NormalPreferencesStore,
    private val compatibilityEngine: CompatibilityEngine,
    private val reportExporter: CompatibilityReportExporter,
    private val installerChecker: InstallerChecker,
    private val legalConsent: LegalConsentRepository,
    private val appearancePreferences: AppearancePreferences,
    private val dispatcherProvider: DispatcherProvider,
    private val dndEngine: DndEngine,
    @ApplicationContext private val context: Context,
) : MviViewModel<SettingsUiState, SettingsIntent, SettingsEffect>(
    SettingsUiState(
        activeLanguageTag = AppLanguages.activeTag(context),
        fontScalePercent = appearancePreferences.state.value.fontScalePercent,
        reduceAnimations = appearancePreferences.state.value.reduceAnimations,
        selectedCorner = OverlayService.savedCorner(context),
        breakReminderIntervalInput = SettingsUiState.REMINDER_DEFAULT_MINUTES.toString(),
        legalState = legalConsent.state.value,
    ),
) {
    private var reportJob: Job? = null

    init {
        viewModelScope.launch(dispatcherProvider.io) {
            uiSubscriptionCount.map { it > 0 }.distinctUntilChanged().collectLatest { visible ->
                if (visible) {
                    thermalEngine.observeThermalSnapshots()
                        .catch { setState { copy(thermal = null) } }
                        .collect { setState { copy(thermal = it) } }
                }
            }
        }
        viewModelScope.launch {
            authorization.state.collect { auth ->
                setState {
                    copy(
                        authMode = auth.mode,
                        rootAvailable = auth.isRootAvailable,
                        adbAvailable = auth.isShellLegacyAvailable || auth.isShellTlsAvailable,
                    )
                }
            }
        }
        viewModelScope.launch { vipManager.vipState.collect { vip -> setState { copy(vip = vip) } } }
        viewModelScope.launch {
            postOptimizeGuard.state.collect { guard -> setState { copy(postOptimizeGuard = guard) } }
        }
        viewModelScope.launch {
            postOptimizeGuard.pendingGuards.collect { pending -> setState { copy(pendingGuardCount = pending.size) } }
        }
        viewModelScope.launch {
            consentManager.consentStatus.collect { status ->
                setState { copy(consentStatus = status, canRequestAds = consentManager.canRequestAds) }
            }
        }
        viewModelScope.launch {
            legalConsent.state.collect { legal -> setState { copy(legalState = legal) } }
        }
        viewModelScope.launch {
            appearancePreferences.state.collect { prefs ->
                setState {
                    copy(
                        fontScalePercent = prefs.fontScalePercent,
                        reduceAnimations = prefs.reduceAnimations,
                    )
                }
            }
        }
        viewModelScope.launch {
            OverlayService.status.collectLatest { status ->
                setState {
                    copy(
                        overlayRunning = status.running,
                        selectedCorner = if (status.running) status.corner ?: selectedCorner
                        else OverlayService.savedCorner(context),
                        message = status.error?.let { SettingsMessage.Text(it) } ?: message,
                    )
                }
            }
        }
        refresh()
        loadReport()
    }

    @Suppress("CyclomaticComplexMethod")
    override fun onIntent(intent: SettingsIntent) {
        when (intent) {
            SettingsIntent.Refresh -> refresh()
            SettingsIntent.DismissMessage -> setState { copy(message = null) }
            is SettingsIntent.SelectCategory -> setState { copy(selectedCategory = intent.category) }
            SettingsIntent.OpenLanguagePicker -> setState { copy(languagePickerOpen = true, languageQuery = "") }
            SettingsIntent.CloseLanguagePicker -> setState { copy(languagePickerOpen = false, languageQuery = "") }
            is SettingsIntent.UpdateLanguageQuery -> setState { copy(languageQuery = intent.value) }
            is SettingsIntent.SelectLanguage -> selectLanguage(intent.tag)
            SettingsIntent.CancelLanguageChange -> if (!currentState.languageAdLoading) {
                setState { copy(pendingLanguageTag = null) }
            }
            SettingsIntent.ConfirmLanguageChange -> confirmLanguageChange()
            is SettingsIntent.SelectFontScale -> appearancePreferences.setFontScalePercent(intent.percent)
            is SettingsIntent.ToggleReduceAnimations -> appearancePreferences.setReduceAnimations(intent.enabled)
            is SettingsIntent.SelectChannel -> selectChannel(intent.channel)
            SettingsIntent.OpenNotificationSettings -> emitEffect(SettingsEffect.OpenNotificationSettings)
            SettingsIntent.AskRollback -> setState { copy(rollbackConfirmOpen = true) }
            SettingsIntent.DismissRollback -> setState { copy(rollbackConfirmOpen = false) }
            SettingsIntent.ConfirmRollback -> rollbackNow()
            is SettingsIntent.ToggleOverlay -> toggleOverlay(intent.enabled)
            is SettingsIntent.SelectOverlayCorner -> selectCorner(intent.corner)
            is SettingsIntent.UpdateBreakReminderInterval -> setState {
                copy(breakReminderIntervalInput = intent.value.filter { it in '0'..'9' }.take(REMINDER_INPUT_DIGITS))
            }
            SettingsIntent.ApplyBreakReminder -> applyBreakReminder()
            SettingsIntent.DisableBreakReminder -> configureBreakReminder(0)
            SettingsIntent.OpenWhitelistPicker -> openWhitelistPicker()
            SettingsIntent.CloseWhitelistPicker -> setState { copy(whitelistPickerOpen = false, whitelistQuery = "") }
            is SettingsIntent.UpdateWhitelistQuery -> setState { copy(whitelistQuery = intent.value) }
            is SettingsIntent.AddWhitelistApp -> changeWhitelist(null) {
                neverOptimizeList.updateAndVerify(intent.packageName, true)
            }
            is SettingsIntent.RemoveWhitelistApp -> changeWhitelist(null) {
                neverOptimizeList.updateAndVerify(intent.packageName, false)
            }
            SettingsIntent.AskClearWhitelist -> setState { copy(whitelistClearConfirmOpen = true) }
            SettingsIntent.DismissClearWhitelist -> setState { copy(whitelistClearConfirmOpen = false) }
            SettingsIntent.ConfirmClearWhitelist -> {
                setState { copy(whitelistClearConfirmOpen = false) }
                changeWhitelist(R.string.settings_whitelist_cleared) { neverOptimizeList.clearUserWhitelist() }
            }
            is SettingsIntent.SelectDndProfile -> {
                preferences.saveDndProfile(intent.profile)
                setState { copy(dndProfile = preferences.dndProfile()) }
            }
            SettingsIntent.ReloadReport -> loadReport(forceRefresh = true)
            SettingsIntent.ExportReport -> exportReport()
            SettingsIntent.ManagePrivacy -> updateConsent { }
            SettingsIntent.AllowAds -> updateConsent { consentManager.grantConsent() }
            SettingsIntent.RevokeConsent -> updateConsent(showForm = false) { consentManager.revokeConsent() }
            SettingsIntent.OpenLegalDialog -> setState { copy(legalDialogOpen = true) }
            SettingsIntent.CloseLegalDialog -> setState { copy(legalDialogOpen = false) }
            SettingsIntent.AcceptLegalTerms -> {
                val updated = legalConsent.acceptCurrentVersion()
                setState { copy(legalState = updated, legalDialogOpen = false) }
            }
        }
    }

    private fun showMessage(@StringRes id: Int) = setState { copy(message = SettingsMessage.Res(id)) }

    private fun refresh() {
        refreshReminder()
        setState { copy(dndProfile = preferences.dndProfile(), dndState = dndEngine.readState()) }
        viewModelScope.launch(dispatcherProvider.io) {
            try {
                reloadWhitelist()
                val pendingRecovery = coordinator.hasPendingRecovery()
                val recording = runCatching { recordingGuard.inspectScreenRecording() }.getOrNull()
                val installer = installerChecker.check()
                setState {
                    copy(
                        preferredChannel = authorization.preferredChannel(),
                        notificationsEnabled = areNotificationsEnabled(),
                        hasOverlayPermission = OverlayPermissionHelper.hasOverlayPermission(context),
                        hasPendingRecovery = pendingRecovery,
                        recording = recording,
                        installer = installer,
                        canRequestAds = consentManager.canRequestAds,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setState { copy(hasPendingRecovery = true) }
                showMessage(R.string.message_could_not_check_recovery_no_records_are_discarded_24)
            }
        }
    }

    private fun reloadWhitelist() {
        val user = neverOptimizeList.getUserWhitelistedPackages()
        val total = (neverOptimizeList.getSystemExemptPackages() + user).size
        val apps = user.map { WhitelistApp(it, appLabel(it)) }.sortedBy { it.label.lowercase() }
        setState {
            copy(
                protectedAppCount = total,
                whitelistApps = apps,
                whitelistCandidates = whitelistCandidates.filter { neverOptimizeList.isAddable(it.packageName) },
            )
        }
    }

    private fun appLabel(packageName: String): String = runCatching {
        val manager = context.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    private fun openWhitelistPicker() {
        setState { copy(whitelistPickerOpen = true, whitelistQuery = "", whitelistCandidatesLoading = true) }
        viewModelScope.launch(dispatcherProvider.io) {
            val candidates = launcherPackages()
                .filter { neverOptimizeList.isAddable(it) }
                .map { WhitelistApp(it, appLabel(it)) }
                .sortedBy { it.label.lowercase() }
            setState { copy(whitelistCandidates = candidates, whitelistCandidatesLoading = false) }
        }
    }

    @Suppress("DEPRECATION")
    private fun launcherPackages(): Set<String> {
        val manager = context.packageManager
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                manager.queryIntentActivities(query, 0)
            }
        }.getOrDefault(emptyList())
        return resolved.map { it.activityInfo.packageName }.toSet()
    }

    private fun changeWhitelist(@StringRes successMessage: Int?, change: () -> Boolean) {
        if (currentState.whitelistBusy) return
        setState { copy(whitelistBusy = true) }
        viewModelScope.launch(dispatcherProvider.io) {
            val saved = runCatching(change).getOrDefault(false)
            reloadWhitelist()
            setState {
                copy(
                    whitelistBusy = false,
                    message = when {
                        !saved -> SettingsMessage.Res(R.string.settings_whitelist_save_failed)
                        successMessage != null -> SettingsMessage.Res(successMessage)
                        else -> message
                    },
                )
            }
        }
    }

    private fun areNotificationsEnabled(): Boolean = runCatching {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }.getOrDefault(false)

    private fun selectLanguage(tag: String) {
        if (tag == currentState.activeLanguageTag) {
            setState { copy(languagePickerOpen = false, languageQuery = "") }
            return
        }
        if (AppLanguages.selectable.none { it.tag == tag }) return
        setState { copy(languagePickerOpen = false, languageQuery = "") }
        viewModelScope.launch {
            if (adsManager.canAttemptLanguageRewardedAd()) {
                setState { copy(pendingLanguageTag = tag) }
            } else {
                applyLanguageDirect(tag)
            }
        }
    }

    private fun applyLanguageDirect(tag: String) {
        setState {
            copy(
                activeLanguageTag = tag,
                pendingLanguageTag = null,
                languageAdLoading = false,
                message = SettingsMessage.Res(R.string.settings_language_changed),
            )
        }
        AppLanguages.applyAppLanguage(tag)
    }

    private fun confirmLanguageChange() {
        val tag = currentState.pendingLanguageTag ?: return
        if (currentState.languageAdLoading) return
        setState { copy(languageAdLoading = true) }
        viewModelScope.launch {
            try {
                when (adsManager.watchAdForLanguageChange()) {
                    LanguageAdResult.Rewarded,
                    LanguageAdResult.NoAdsOrConnection,
                    LanguageAdResult.ConsentMissing,
                    LanguageAdResult.Failed -> applyLanguageDirect(tag)
                    LanguageAdResult.ClosedWithoutReward -> showMessage(R.string.settings_language_ad_closed)
                    LanguageAdResult.BlockedByGameSession -> showMessage(R.string.settings_language_ad_game)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                applyLanguageDirect(tag)
            } finally {
                setState { copy(languageAdLoading = false, pendingLanguageTag = null) }
            }
        }
    }

    private fun selectChannel(channel: PreferredChannel) {
        if (currentState.channelBusy) return
        setState { copy(channelBusy = true, preferredChannel = channel) }
        viewModelScope.launch(dispatcherProvider.io) {
            try {
                authorization.selectPreferredChannel(channel)
                authorization.refresh(probeRoot = channel == PreferredChannel.ROOT)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showMessage(R.string.settings_channel_failed)
            } finally {
                setState { copy(channelBusy = false, preferredChannel = authorization.preferredChannel()) }
            }
        }
    }

    private fun rollbackNow() {
        if (currentState.rollbackRunning) return
        setState { copy(rollbackConfirmOpen = false, rollbackRunning = true) }
        viewModelScope.launch(dispatcherProvider.io) {
            try {
                coordinator.recoverNow()
                val stillPending = coordinator.hasPendingRecovery()
                showMessage(
                    if (stillPending) R.string.settings_rollback_incomplete else R.string.settings_rollback_done,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showMessage(R.string.settings_rollback_incomplete)
            } finally {
                setState { copy(rollbackRunning = false) }
                refresh()
            }
        }
    }

    private fun toggleOverlay(enabled: Boolean) {
        if (enabled && !OverlayPermissionHelper.hasOverlayPermission(context)) {
            emitEffect(SettingsEffect.OpenOverlayPermission)
            return
        }
        if (enabled) {
            OverlayService.start(context, OverlayConfigStore(context).load().copy(corner = currentState.selectedCorner))
        } else {
            OverlayService.stop(context)
        }
    }

    private fun selectCorner(corner: OverlayCorner) {
        viewModelScope.launch(dispatcherProvider.io) {
            if (!OverlayService.saveCorner(context, corner)) {
                showMessage(R.string.message_could_not_save_the_monitor_position_29)
                return@launch
            }
            setState { copy(selectedCorner = corner) }
            if (OverlayService.status.value.running) {
                withContext(dispatcherProvider.main) {
                    OverlayService.updateConfig(context, OverlayConfigStore(context).load().copy(corner = corner))
                }
            }
        }
    }

    private fun configuredReminderMinutes(): Int {
        val enabled = preferences.getBoolean(REMINDER_KEY_ENABLED, false)
        val stored = preferences.getInt(REMINDER_KEY_INTERVAL, 0)
        return if (enabled && stored in SettingsUiState.REMINDER_RANGE) stored else 0
    }

    private fun refreshReminder() {
        val saved = configuredReminderMinutes()
        setState {
            copy(
                breakReminderConfiguredMinutes = saved,
                breakReminderIntervalInput = if (saved > 0) saved.toString()
                else SettingsUiState.REMINDER_DEFAULT_MINUTES.toString(),
                breakReminderDeliveryStatus = breakReminderEngine.lastDeliveryStatus,
            )
        }
    }

    private fun applyBreakReminder() {
        val minutes = currentState.breakReminderIntervalInput.toIntOrNull()
        if (minutes != null && minutes in SettingsUiState.REMINDER_RANGE) configureBreakReminder(minutes)
        else showMessage(R.string.message_choose_between_1_and_240_minutes_21)
    }

    private fun configureBreakReminder(minutes: Int) {
        if (currentState.breakReminderSaving) return
        setState { copy(breakReminderSaving = true) }
        viewModelScope.launch(dispatcherProvider.io) {
            try {
                val result = breakReminderEngine.configureBreakInterval(minutes)
                setState {
                    copy(
                        breakReminderConfiguredMinutes = configuredReminderMinutes(),
                        breakReminderDeliveryStatus = breakReminderEngine.lastDeliveryStatus,
                        notificationsEnabled = areNotificationsEnabled(),
                        message = SettingsMessage.Text(result.details),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showMessage(R.string.message_could_not_finish_configuring_the_reminder_check_its_sta_28)
            } finally {
                setState { copy(breakReminderSaving = false) }
            }
        }
    }

    private fun loadReport(forceRefresh: Boolean = false) {
        if (reportJob?.isActive == true) return
        setState { copy(reportLoading = true, reportFailed = false) }
        reportJob = viewModelScope.launch {
            try {
                val report = withContext(
                    dispatcherProvider.io
                ) { compatibilityEngine.evaluateCompatibility(forceRefresh) }
                setState { copy(report = report, reportLoading = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setState { copy(reportLoading = false, reportFailed = true) }
            }
        }
    }

    private fun exportReport() {
        val report = currentState.report ?: return
        if (!reportExporter.shareReport(context, report)) showMessage(R.string.settings_report_export_failed)
    }

    private fun updateConsent(showForm: Boolean = true, change: suspend () -> Unit) {
        if (currentState.privacyBusy) return
        setState { copy(privacyBusy = true) }
        viewModelScope.launch {
            try {
                change()
                if (showForm) adsManager.showPrivacyOptions()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showMessage(R.string.settings_privacy_failed)
            } finally {
                setState {
                    copy(
                        privacyBusy = false,
                        consentStatus = consentManager.consentStatus.value,
                        canRequestAds = consentManager.canRequestAds,
                    )
                }
            }
        }
    }

    private companion object {
        const val REMINDER_INPUT_DIGITS = 3
        const val REMINDER_KEY_INTERVAL = "break_reminder_interval_min"
        const val REMINDER_KEY_ENABLED = "break_reminder_enabled_v1"
    }
}
