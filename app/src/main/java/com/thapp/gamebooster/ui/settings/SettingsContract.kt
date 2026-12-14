package com.thapp.gamebooster.ui.settings

import com.thapp.gamebooster.engines.dnd.DndState
import com.thapp.gamebooster.engines.dnd.DndGamingProfile
import androidx.annotation.StringRes
import com.thapp.gamebooster.BuildConfig
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ads.PrivacyConsentStatus
import com.thapp.gamebooster.ads.security.InstallerCheckResult
import com.thapp.gamebooster.ads.vip.VipState
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.compat.report.CompatibilityReport
import com.thapp.gamebooster.core.legal.AppVersionStamp
import com.thapp.gamebooster.core.legal.LegalPolicyState
import com.thapp.gamebooster.core.mvi.UiEffect
import com.thapp.gamebooster.core.mvi.UiIntent
import com.thapp.gamebooster.core.mvi.UiState
import com.thapp.gamebooster.engines.guard.PostOptimizeGuardState
import com.thapp.gamebooster.engines.recording.RecordingStatus
import com.thapp.gamebooster.engines.thermal.ThermalSnapshot
import com.thapp.gamebooster.monitor.overlay.OverlayCorner
import com.thapp.gamebooster.privileged.AuthorizationChannelPolicy.PreferredChannel
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
enum class SettingsCategory(@param:StringRes val titleRes: Int, val glyph: BoosterGlyph) {
    LANGUAGE(R.string.settings_cat_language, BoosterGlyph.GLOBE),
    APPEARANCE(R.string.settings_cat_appearance, BoosterGlyph.LAYERS),
    OVERLAY(R.string.settings_cat_overlay_monitoring, BoosterGlyph.CHART),
    BREAK_REMINDERS(R.string.settings_cat_break_reminders, BoosterGlyph.BOOST),
    WHITELIST(R.string.settings_cat_whitelist, BoosterGlyph.GRID),
    PERMISSIONS(R.string.settings_cat_permissions, BoosterGlyph.SHIELD),
    PRIVACY(R.string.settings_cat_privacy_ads, BoosterGlyph.USER),
    ABOUT(R.string.settings_cat_about, BoosterGlyph.VIP),
}

data class WhitelistApp(val packageName: String, val label: String)

sealed interface SettingsMessage {
    data class Res(@param:StringRes val id: Int) : SettingsMessage
    data class Text(val value: String) : SettingsMessage
}

data class SettingsUiState(
    val selectedCategory: SettingsCategory = SettingsCategory.LANGUAGE,
    val message: SettingsMessage? = null,
    val activeLanguageTag: String = AppLanguages.FALLBACK_TAG,
    val fontScalePercent: Int = AppearancePrefsState.DEFAULT_FONT_SCALE_PERCENT,
    val reduceAnimations: Boolean = false,
    val languagePickerOpen: Boolean = false,
    val languageQuery: String = "",
    val pendingLanguageTag: String? = null,
    val languageAdLoading: Boolean = false,
    val authMode: AuthorizationMode = AuthorizationMode.NORMAL,
    val rootAvailable: Boolean = false,
    val adbAvailable: Boolean = false,
    val preferredChannel: PreferredChannel = PreferredChannel.AUTO,
    val channelBusy: Boolean = false,
    val notificationsEnabled: Boolean = false,
    val vip: VipState = VipState.Initial,
    val postOptimizeGuard: PostOptimizeGuardState = PostOptimizeGuardState.Idle,
    val pendingGuardCount: Int = 0,
    val thermal: ThermalSnapshot? = null,
    val recording: RecordingStatus? = null,
    val hasPendingRecovery: Boolean = false,
    val rollbackConfirmOpen: Boolean = false,
    val rollbackRunning: Boolean = false,
    val hasOverlayPermission: Boolean = false,
    val overlayRunning: Boolean = false,
    val selectedCorner: OverlayCorner = OverlayCorner.TOP_START,
    val breakReminderIntervalInput: String = "",
    val breakReminderConfiguredMinutes: Int = 0,
    val breakReminderSaving: Boolean = false,
    val breakReminderDeliveryStatus: String = "",
    val dndProfile: DndGamingProfile = DndGamingProfile.COMPETITIVE_PRIORITY,
    val dndState: DndState? = null,
    val protectedAppCount: Int = 0,
    val whitelistApps: List<WhitelistApp> = emptyList(),
    val whitelistCandidates: List<WhitelistApp> = emptyList(),
    val whitelistCandidatesLoading: Boolean = false,
    val whitelistPickerOpen: Boolean = false,
    val whitelistQuery: String = "",
    val whitelistClearConfirmOpen: Boolean = false,
    val whitelistBusy: Boolean = false,
    val report: CompatibilityReport? = null,
    val reportLoading: Boolean = true,
    val reportFailed: Boolean = false,
    val consentStatus: PrivacyConsentStatus = PrivacyConsentStatus.UNKNOWN,
    val canRequestAds: Boolean = false,
    val privacyBusy: Boolean = false,
    val installer: InstallerCheckResult? = null,
    val legalState: LegalPolicyState = LegalPolicyState(
        currentVersion = AppVersionStamp(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE.toLong(),
        ),
    ),
    val legalDialogOpen: Boolean = false,
) : UiState {
    val isBreakReminderInputValid: Boolean
        get() = breakReminderIntervalInput.toIntOrNull()?.let { it in REMINDER_RANGE } == true

    companion object {
        val REMINDER_RANGE = 1..240
        const val REMINDER_DEFAULT_MINUTES = 45
    }
}

sealed interface SettingsIntent : UiIntent {
    data object Refresh : SettingsIntent
    data object DismissMessage : SettingsIntent
    data class SelectCategory(val category: SettingsCategory) : SettingsIntent
    data object OpenLanguagePicker : SettingsIntent
    data object CloseLanguagePicker : SettingsIntent
    data class UpdateLanguageQuery(val value: String) : SettingsIntent
    data class SelectLanguage(val tag: String) : SettingsIntent
    data object CancelLanguageChange : SettingsIntent
    data object ConfirmLanguageChange : SettingsIntent
    data class SelectFontScale(val percent: Int) : SettingsIntent
    data class ToggleReduceAnimations(val enabled: Boolean) : SettingsIntent
    data class SelectChannel(val channel: PreferredChannel) : SettingsIntent
    data object OpenNotificationSettings : SettingsIntent
    data object AskRollback : SettingsIntent
    data object DismissRollback : SettingsIntent
    data object ConfirmRollback : SettingsIntent
    data class ToggleOverlay(val enabled: Boolean) : SettingsIntent
    data class SelectOverlayCorner(val corner: OverlayCorner) : SettingsIntent
    data class UpdateBreakReminderInterval(val value: String) : SettingsIntent
    data object ApplyBreakReminder : SettingsIntent
    data object DisableBreakReminder : SettingsIntent
    data class SelectDndProfile(val profile: DndGamingProfile) : SettingsIntent
    data object OpenWhitelistPicker : SettingsIntent
    data object CloseWhitelistPicker : SettingsIntent
    data class UpdateWhitelistQuery(val value: String) : SettingsIntent
    data class AddWhitelistApp(val packageName: String) : SettingsIntent
    data class RemoveWhitelistApp(val packageName: String) : SettingsIntent
    data object AskClearWhitelist : SettingsIntent
    data object DismissClearWhitelist : SettingsIntent
    data object ConfirmClearWhitelist : SettingsIntent
    data object ReloadReport : SettingsIntent
    data object ExportReport : SettingsIntent
    data object ManagePrivacy : SettingsIntent
    data object AllowAds : SettingsIntent
    data object RevokeConsent : SettingsIntent
    data object OpenLegalDialog : SettingsIntent
    data object CloseLegalDialog : SettingsIntent
    data object AcceptLegalTerms : SettingsIntent
}

sealed interface SettingsEffect : UiEffect {
    data object OpenOverlayPermission : SettingsEffect
    data object OpenNotificationSettings : SettingsEffect
}
