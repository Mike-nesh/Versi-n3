package com.thapp.gamebooster.infrastructure.normal

import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.R

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.GameManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.core.result.VerificationStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import com.thapp.gamebooster.monitor.overlay.OverlayConfig
import com.thapp.gamebooster.monitor.overlay.OverlayConfigStore
import com.thapp.gamebooster.monitor.overlay.OverlayCorner
import com.thapp.gamebooster.monitor.overlay.OverlayPermissionHelper
import com.thapp.gamebooster.monitor.overlay.OverlayService
import com.thapp.gamebooster.session.profile.CatalogPresets
import com.thapp.gamebooster.session.profile.GameProfileRepository
import com.thapp.gamebooster.engines.whitelist.NeverOptimizeList
import com.thapp.gamebooster.engines.session.SessionTuningEngine
import com.thapp.gamebooster.engines.session.TuningJournalStore
import com.thapp.gamebooster.engines.dnd.DndEngine
import com.thapp.gamebooster.engines.recording.RecordingGuard
import com.thapp.gamebooster.engines.dnd.DndResult
import com.thapp.gamebooster.infrastructure.persistence.normal.NormalPreferencesStore
import com.thapp.gamebooster.infrastructure.persistence.profile.GameProfileBinaryCodec
import com.thapp.gamebooster.ui.profiles.ActiveProfileBus
import com.thapp.gamebooster.ui.settings.AppearancePreferences

internal const val POST_SESSION_DND_KEY = "post_session_dnd_5m"
internal const val TIMED_DND_FILTER_KEY = "timed_dnd_restore_filter"
internal const val TIMED_DND_EXPIRES_KEY = "timed_dnd_expires_ms"
internal const val PREVIOUS_PROFILE_PREFIX = "prev_game_profile_"
internal const val RECORDING_ADDED_KEY = "recording_protection_added"

internal fun previousProfileKey(packageName: String) = PREVIOUS_PROFILE_PREFIX + packageName

internal fun NormalPreferencesStore.recordingAddedPackages(): Set<String> =
    getString(RECORDING_ADDED_KEY).orEmpty().split(',').filter { it.isNotEmpty() }.toSet()

private const val DND_30_MIN = 30
private const val DND_60_MIN = 60
private const val DND_120_MIN = 120
private const val MILLIS_PER_MINUTE = 60_000L

private const val ALLOWLIST_PARTS_LIMIT = 2
private const val FALLBACK_DISPLAY_HZ = 60
private const val OVERLAY_STOP_TIMEOUT_MILLIS = 4_000L
private const val OVERLAY_UPDATE_TIMEOUT_MILLIS = 5_000L
private const val OVERLAY_GREEN_ARGB = 0xFF80FFAB
private const val OVERLAY_AMBER_ARGB = 0xFFFFD180
private const val OVERLAY_DEFAULT_ARGB = 0xFFE8EAED

@Suppress("LongParameterList")
class CatalogNormalActions @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profiles: GameProfileRepository,
    private val whitelist: NeverOptimizeList,
    private val tuning: SessionTuningEngine,
    private val compatibility: com.thapp.gamebooster.compat.engine.OperationCompatibilityGate,
    private val appearance: AppearancePreferences,
    private val journalStore: TuningJournalStore,
    private val prefsStore: NormalPreferencesStore,
    private val dnd: DndEngine,
    private val recordingGuard: RecordingGuard,
) {
    @Suppress("DEPRECATION")
    private fun recorderPackages(): Set<String> {
        val installed = runCatching {
            context.packageManager.getInstalledApplications(0).map { it.packageName }
        }.getOrDefault(emptyList())
        return RecordingGuard.KNOWN_RECORDER_PACKAGES +
            installed.filter { it != context.packageName && recordingGuard.isProtectedRecorderPackage(it) }
    }

    suspend fun executeCatalogAction(number: Int, pkg: String, value: String? = null): OperationReport {
        compatibility.deny(number, pkg, value, tuning.selectedMode)?.let { return it }
        val operation = OperationId.fromLegacyNumber(number)
        if (operation == OperationId.WHITELIST_DE_USUARIO_APPS_QUE_NUNCA_SE_TOCAN) {
            val fields = requireNotNull(value).split(':', limit = ALLOWLIST_PARTS_LIMIT)
            val before = whitelist.getUserWhitelistedPackages()
            val saved = whitelist.updateAndVerify(fields[1], fields[0] == "add")
            return configurationReport(context.getString(R.string.actions_message_app_allowlist_0),
                context.getString(R.string.actions_message_sharedpreferences_commit_followed_by_readback_1),
                    before.toString(), whitelist.getUserWhitelistedPackages().toString(), saved)
        }
        if (operation in setOf(OperationId.GAME_PROFILE_PRESET, OperationId.GAME_GENRE_PROFILE)) {
            val previous = profiles.getProfile(pkg) ?: error(context.getString(
                R.string.actions_message_select_and_save_a_game_profile_first_2))
            val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) context.getSystemService(
                PowerManager::class.java)?.currentThermalStatus else null
            val profile = CatalogPresets.configureCatalogPreset(previous, requireNotNull(value), tuning.supportedRates(
                ).maxOrNull()?.toInt() ?: FALLBACK_DISPLAY_HZ, thermal) { context.getString(R.string.preset_unknown) }
            val previousKey = previousProfileKey(pkg)
            val hadPrevious = prefsStore.getString(previousKey) != null
            check(hadPrevious || prefsStore.putStringAndVerify(previousKey, GameProfileBinaryCodec.encode(previous))) {
                context.getString(R.string.profiles_message_could_not_save_the_profile_1)
            }
            val result = ActiveProfileBus.saveAndSelect(profile)
            val saved = result is GameProfileRepository.ProfileSaveResult.Saved && profiles.getProfile(pkg) == profile
            if (!saved && !hadPrevious) prefsStore.removeKeyAndVerify(previousKey)
            return configurationReport(context.getString(R.string.actions_message_configure_profile_3),
                context.getString(R.string.actions_message_preset_saved_it_takes_effect_when_the_session_starts_wi_4),
                previous.toString(), context.getString(
                    R.string.actions_message_1_s_nconfiguration_saved_privileged_settings_have_not_b_5, profile), saved)
        }
        if (operation in setOf(OperationId.OVERLAY_METRICS,
            OperationId.OVERLAY_CONFIGURATION)) return overlay(number, requireNotNull(value))
        if (operation == OperationId.DND_TEMPORAL_CON_TEMPORIZADOR_30M_1H_2H) {
            return applyTimedDnd(value)
        }
        if (operation == OperationId.MODO_INMERSIVO_PROPIA_APP) {
            val prev = appearance.state.value.immersiveMode
            val next = !prev
            appearance.setImmersiveMode(next)
            return configurationReport(
                context.getString(R.string.catalog_app_immersive_bars_294),
                "WindowInsetsControllerCompat",
                prev.toString(),
                appearance.state.value.immersiveMode.toString(),
                appearance.state.value.immersiveMode == next,
            )
        }
        if (operation == OperationId.MODO_POST_SESION_EXTENDER_DND_5_MIN) {
            val prev = prefsStore.getBoolean(POST_SESSION_DND_KEY, false)
            val next = !prev
            val ok = prefsStore.putBooleanAndVerify(POST_SESSION_DND_KEY, next)
            return configurationReport(
                context.getString(R.string.catalog_post_session_dnd_5m_290),
                "NormalPreferencesStore",
                prev.toString(),
                prefsStore.getBoolean(POST_SESSION_DND_KEY, false).toString(),
                ok,
            )
        }
        if (operation == OperationId.KILLBACKGROUNDPROCESSES_DE_APPS_NO_EXENTAS) {
            val am = context.getSystemService(ActivityManager::class.java)
            val exempt = whitelist.getUserWhitelistedPackages() + context.packageName + pkg
            val targets = am?.runningAppProcesses.orEmpty()
                .flatMap { it.pkgList.orEmpty().toList() }
                .filter { it !in exempt }
                .distinct()
            targets.forEach { target -> runCatching { am?.killBackgroundProcesses(target) } }
            return configurationReport(
                context.getString(R.string.catalog_clear_background_apps_296),
                "ActivityManager.killBackgroundProcesses",
                "running=${targets.size}",
                "requested=${targets.size}",
                am != null,
            )
        }
        if (operation == OperationId.RECORDING_PROTECTION) {
            val before = whitelist.getUserWhitelistedPackages()
            val recorders = recorderPackages().filter { whitelist.isAddable(it) }
            val tracked = prefsStore.recordingAddedPackages() + recorders
            val trackedSaved = tracked.isEmpty() ||
                prefsStore.putStringAndVerify(RECORDING_ADDED_KEY, tracked.joinToString(","))
            val saved = trackedSaved && recorders.map { whitelist.updateAndVerify(it, true) }.all { it }
            return configurationReport(context.getString(
                R.string.actions_message_protect_known_recording_apps_6), context.getString(
                    R.string.actions_message_persistent_exclusion_list_recording_continues_7),
                before.toString(), whitelist.getUserWhitelistedPackages().toString(), saved)
        }
        val detail = when (operation) {
            OperationId.SNAPSHOT_Y_ROLLBACK_AUTOMATICO_EN_BOOT_EMERGENCY -> context.getString(
                R.string.actions_message_pending_recovery_journal_1_s_the_service_restores_setti_8,
                    (tuning.hasPendingTuningRestore()).toString())
            OperationId.SAFE_REVERSIBLE_MODE -> context.getString(
                R.string.actions_message_required_safeguards_are_active_enabled_writes_use_a_sna_9)
            OperationId.AIRPLANE_SETTINGS -> {
                withContext(Dispatchers.Main) {
                    context.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                context.getString(R.string.actions_message_settings_opened_you_can_change_airplane_mode_manually_g_10)
            }
            OperationId.THERMAL_SESSION_GUARD, OperationId.THERMAL_DIAGNOSTIC -> {
                val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) context.getSystemService(
                    PowerManager::class.java)?.currentThermalStatus else null
                context.getString(R.string.actions_message_android_thermal_status_1_s_11,
                    status ?: context.getString(R.string.screen_no_reading)) +
                    if (operation == OperationId.THERMAL_SESSION_GUARD) context.getString(
                        R.string.actions_message_session_protection_was_evaluated_check_the_recovery_rep_12) else context.getString(R.string.actions_message_single_reading_it_does_not_measure_cpu_temperature_or_e_13)
            }
            OperationId.CONNECTION_DIAGNOSTIC -> {
                val manager = context.getSystemService(ConnectivityManager::class.java)
                val caps = manager?.activeNetwork?.let { manager.getNetworkCapabilities(it) }
                if (caps == null) context.getString(R.string.actions_message_could_not_read_an_active_network_14) else {
                    val transport = when {
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> context.getString(
                            R.string.actions_message_mobile_15)
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                        else -> context.getString(R.string.state_other)
                    }
                    context.getString(R.string.actions_message_transport_1_s_internet_2_s_16, transport,
                        (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).toString()) +
                        context.getString(
                            R.string.actions_message_validated_1_s_this_does_not_measure_ping_17,
                                (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).toString())
                }
            }
            OperationId.PERMISSION_DIAGNOSTIC -> {
                val usage = context.getSystemService(AppOpsManager::class.java)?.let { appOps ->
                    val mode = appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(),
                        context.packageName,
                    )
                    mode == AppOpsManager.MODE_ALLOWED
                } == true
                val dnd = context.getSystemService(
                    NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
                context.getString(
                    R.string.actions_message_usage_access_1_s_do_not_disturb_2_s_overlay_3_s_no_perm_18,
                        (usage).toString(), (dnd).toString(), (Settings.canDrawOverlays(context)).toString())
            }
            OperationId.GAME_DIAGNOSTIC -> {
                val info = context.packageManager.getApplicationInfo(pkg, 0)
                context.getString(R.string.actions_message_installed_true_launchable_1_s_19,
                    (context.packageManager.getLaunchIntentForPackage(pkg) != null).toString()) +
                    context.getString(
                        R.string.actions_message_game_category_1_s_this_category_does_not_guarantee_game_20,
                            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                                info.category == ApplicationInfo.CATEGORY_GAME).toString())
            }
            OperationId.CONSULTAR_GAMEMANAGER_ANDROID_12 -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val gm = context.getSystemService(GameManager::class.java)
                    "GameManager.gameMode=${gm?.gameMode ?: -1}"
                } else {
                    "Android 12+ GameManager unavailable (API ${Build.VERSION.SDK_INT})"
                }
            }
            OperationId.HISTORIAL_DE_SESIONES_CON_METRICAS -> {
                val journalCount = journalStore.load().size
                val reportCount = tuning.reports.value.size
                "snapshots=$journalCount, reports=$reportCount, pending=${tuning.hasPendingTuningRestore()}"
            }
            OperationId.COMPARATIVA_ANTES_DESPUES_POR_BOOST -> {
                val last = tuning.reports.value.firstOrNull()
                if (last == null) {
                    "snapshots=${journalStore.load().size}, pending=${tuning.hasPendingTuningRestore()}"
                } else {
                    "${last.action}: ${last.previousState.orEmpty()} -> ${last.newState}"
                }
            }
            else -> context.getString(R.string.actions_message_unknown_diagnostic_21)
        }
        return OperationReport.notExecuted(context.getString(R.string.actions_message_catalog_query_22),
            context.getString(R.string.actions_message_public_android_api_23), detail,
            verificationStatus = VerificationStatus.NOT_APPLICABLE)
    }

    private suspend fun applyTimedDnd(value: String?): OperationReport {
        val actionTitle = context.getString(R.string.catalog_timed_dnd_288)
        val minutes = value?.toIntOrNull()?.takeIf {
            it in setOf(DND_30_MIN, DND_60_MIN, DND_120_MIN)
        } ?: DND_60_MIN
        val current = dnd.readState()
        val mode = prefsStore.dndProfile().targetMode
        val requested = dnd.describeFilter(mode.interruptionFilter)
        val method = "DndEngine: $requested ($minutes min)"
        fun report(after: String, success: Boolean, accessMissing: Boolean = false) = prefsStore.buildDndReport(
            actionTitle, method, dnd.describeFilter(current.interruptionFilter), after, success, requested,
            accessMissing,
        )
        if (!current.hasPolicyAccess) {
            return report(dnd.describeFilter(current.interruptionFilter), success = false, accessMissing = true)
        }
        if (prefsStore.getInt(TIMED_DND_FILTER_KEY, Int.MIN_VALUE) == Int.MIN_VALUE && current.isKnown) {
            prefsStore.putIntAndVerify(TIMED_DND_FILTER_KEY, current.interruptionFilter)
        }
        val expiresAt = System.currentTimeMillis() + minutes * MILLIS_PER_MINUTE
        prefsStore.putLongAndVerify(TIMED_DND_EXPIRES_KEY, expiresAt)
        TimedDndExpiryReceiver.schedule(context, expiresAt)
        return when (val result = dnd.enable(mode)) {
            is DndResult.Applied, is DndResult.AlreadyActive -> report("$requested (${minutes}m)", success = true)
            is DndResult.PolicyAccessMissing ->
                report(dnd.describeFilter(current.interruptionFilter), success = false, accessMissing = true)
            is DndResult.Failed -> OperationReport.notExecuted(
                action = actionTitle,
                method = method,
                reason = result.reason,
                verificationStatus = VerificationStatus.FAILED,
            )
            is DndResult.VerificationFailed -> report(dnd.describeFilter(result.observedFilter), success = false)
            is DndResult.Restored -> report(dnd.describeFilter(result.currentFilter), success = true)
        }
    }

    private fun configurationReport(action: String, method: String, before: String, after: String,
        verified: Boolean) = OperationReport(
        action, method, OperationReport.AuthorizationRequirement.NORMAL,
        OperationReport.CompatibilityAssessment.SUPPORTED,
        if (verified) OperationReport.ExecutionOutcome.APPLIED else OperationReport.ExecutionOutcome.FAILED,
        if (verified) VerificationStatus.APPLIED_VERIFIED else VerificationStatus.FAILED,
        before, after, false, null,
        if (verified) null else com.thapp.gamebooster.core.result.AppError.Unknown(context.getString(
            R.string.actions_message_the_configuration_change_could_not_be_confirmed_24)),
    )

    private suspend fun overlay(number: Int, value: String): OperationReport {
        val operation = OperationId.fromLegacyNumber(number)
        val store = OverlayConfigStore(context)
        val before = store.load()
        val wasRunning = OverlayService.status.value.running
        if (operation == OperationId.OVERLAY_METRICS && value == "off") {
            withContext(Dispatchers.Main) { OverlayService.stop(context) }
            val stopped = withTimeoutOrNull(OVERLAY_STOP_TIMEOUT_MILLIS) { OverlayService.status.first { !it.running &&
                !it.starting } } != null
            return configurationReport(context.getString(R.string.actions_message_stop_overlay_25),
                context.getString(R.string.actions_message_overlayservice_stop_and_service_confirmation_26),
                context.getString(R.string.state_active_value, (wasRunning).toString()), context.getString(
                    R.string.state_active_value, (OverlayService.status.value.running).toString()), stopped)
        }
        val next = if (operation == OperationId.OVERLAY_CONFIGURATION) {
            val parts = value.split('|')
            before.copy(corner = OverlayCorner.valueOf(parts[0]), textSizeSp = parts[1].toFloat(),
                textColorArgb = when (parts[2]) {
                "green" -> OVERLAY_GREEN_ARGB.toInt(); "amber" -> OVERLAY_AMBER_ARGB.toInt(); else ->
                    OVERLAY_DEFAULT_ARGB.toInt()
            })
        } else before.copy(
            showFps = value in setOf("fps", "all"), showBattery = value in setOf("battery", "all"),
            showMemory = value in setOf("memory", "all"), showTemperature = value in setOf("temperature", "all"),
            showNetwork = value in setOf("network", "all"),
        )
        if (operation == OperationId.OVERLAY_METRICS && !OverlayPermissionHelper.hasOverlayPermission(context)) {
            withContext(Dispatchers.Main) { OverlayPermissionHelper.openPermissionSettings(context) }
            return OperationReport.notExecuted("Overlay", context.getString(
                R.string.actions_message_overlay_permission_27), context.getString(
                    R.string.actions_message_grant_permission_and_try_applying_again_28),
                        verificationStatus = VerificationStatus.AUTHORIZATION_DENIED)
        }
        val keepsPrevious = operation != OperationId.OVERLAY_CONFIGURATION || store.hasPrevious() ||
            store.savePrevious(before)
        check(keepsPrevious && store.save(next)) { context.getString(
            R.string.actions_message_could_not_save_the_overlay_configuration_29) }
        var confirmed = true
        if (wasRunning || operation == OperationId.OVERLAY_METRICS) {
            confirmed = pushOverlayConfig(context, next, wasRunning)
        }
        return configurationReport(context.getString(R.string.actions_message_configure_overlay_30),
            context.getString(R.string.actions_message_preferences_and_overlayservice_confirmation_31),
                before.toString(),
            context.getString(R.string.actions_message_1_s_nfps_is_shown_only_when_measured_data_is_available_32, next), confirmed)
    }
}

internal suspend fun pushOverlayConfig(context: Context, config: OverlayConfig, running: Boolean): Boolean {
    val sent = withContext(Dispatchers.Main) { if (running) OverlayService.updateConfig(context,
        config) else OverlayService.start(context, config) }
    return sent && withTimeoutOrNull(OVERLAY_UPDATE_TIMEOUT_MILLIS) { OverlayService.status.first {
        it.error != null || (it.running && it.config == config) } }?.let { it.running && it.config == config &&
            it.error == null } == true
}
