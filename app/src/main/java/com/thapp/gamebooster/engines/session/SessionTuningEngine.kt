package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.infrastructure.adb_wireless.hasPendingShellSession
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import com.thapp.gamebooster.ads.vip.VipManager
import com.thapp.gamebooster.domain.models.compat.AuthorizationMode
import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.privileged.command.CommandValidator
import com.thapp.gamebooster.privileged.AuthorizationChannelPolicy
import com.thapp.gamebooster.infrastructure.adb_wireless.AdbTunnelCommandTransport
import com.thapp.gamebooster.infrastructure.adb_wireless.RemoteInputPairingService
import com.thapp.gamebooster.privileged.root.RootEngine
import com.thapp.gamebooster.session.profile.GameProfileRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
@android.annotation.SuppressLint("UseKtx")
class SessionTuningEngine @Inject constructor(
    @ApplicationContext internal val context: Context,
    internal val store: TuningJournalStore,
    internal val dnd: SessionDnd,
    internal val root: RootEngine,
    internal val adbTunnel: AdbTunnelCommandTransport,
    internal val adbPairing: RemoteInputPairingService,
    internal val vip: VipManager,
    internal val profiles: GameProfileRepository,
    internal val compatibility: com.thapp.gamebooster.compat.engine.OperationCompatibilityGate,
    internal val display: com.thapp.gamebooster.engines.display.DisplayEngine,
) {
    internal val mutex = store.transactionMutex
    internal val prefs = context.getSharedPreferences("session_tuning", Context.MODE_PRIVATE)
    internal val mutableReports = MutableStateFlow<List<OperationReport>>(emptyList())
    val reports = mutableReports.asStateFlow()
    internal var channel = AuthorizationMode.NORMAL
    internal var inhibitedPackage: String? = null
    @Volatile internal var adaptiveReading: AdaptiveSessionPolicy.Reading? = null
    @Volatile internal var adaptiveActive = false
    internal var adaptiveCandidate: Int? = null
    internal var adaptiveVotes = 0
    internal var lastAdaptiveChange = 0L
    fun adaptiveEnabled(pkg: String?): Boolean = adaptiveActive && pkg != null && prefs.getString(
        "adaptive_pkg", null) == pkg
    fun submitFrameReading(reading: AdaptiveSessionPolicy.Reading) {
        if (reading.revision == revision.value && adaptiveEnabled(reading.pkg)) adaptiveReading = reading
    }

    val selectedMode: AuthorizationMode
        get() {
            val raw = prefs.getString("mode", AuthorizationMode.NORMAL.name)
            val migrated = AuthorizationChannelPolicy.migrateStoredMode(
                raw,
                legacyShellSupported = Build.VERSION.SDK_INT < Build.VERSION_CODES.R,
            )
            if (raw != null && raw != migrated.name) {
                check(prefs.edit().putString("mode", migrated.name).commit())
            }
            return migrated
        }

    fun selectMode(mode: AuthorizationMode) {
        invalidateMeasurements()
        check(prefs.edit().putString("mode", mode.name).commit())
    }

    @Suppress("DEPRECATION")
    fun supportedRates(): List<Float> {
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: return emptyList()
        return (display.supportedRefreshRates.toList() + display.supportedModes.flatMap { mode ->
            listOf(mode.refreshRate) + if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) mode
                .alternativeRefreshRates.toList() else emptyList()
        }).filter { it.isFinite() && it > 0 }.distinct().sorted()
    }

    fun hasPendingTuningRestore(): Boolean = try {
        store.load().isNotEmpty() || store.corruptionReport() != null ||
            dnd.hasPending() || hasExtendedPendingRecovery() || adbTunnel.hasPendingShellSession()
    } catch (_: Exception) {
        true
    }

    fun autoEnabled(pkg: String): Boolean = prefs.getBoolean("auto:$pkg", false)

    fun setAuto(pkg: String, enabled: Boolean) {
        require(CommandValidator.validatePackage(pkg))
        check(prefs.edit().putBoolean("auto:$pkg", enabled).commit())
    }

    fun sessionPackage(): String? = prefs.getString("package", null)

    internal fun boot(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    fun thermalUnsafe(): Boolean =
        SessionSafetyPolicy.thermalUnsafe(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) context
            .getSystemService(PowerManager::class.java)?.currentThermalStatus else null)

    fun batteryLow(): Boolean = SessionSafetyPolicy.batteryUnsafe(context.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))

    internal val transport: TuningTransport = createTransport()

    internal val transaction = TuningTransaction(
        journal = store,
        transport = transport,
        resolveText = { id, args -> context.getString(id, *args) },
        ownerActionNumber = { store.activeActionNumber },
    )

    internal val mutableRevision = MutableStateFlow(0L)
    val revision = mutableRevision.asStateFlow()

    @Synchronized
    fun invalidateMeasurements() {
        mutableRevision.value += 1L
    }

    suspend fun restore(timeoutMillis: Long = 20_000L) = restoreRecorded(timeoutMillis)
    suspend fun applyCatalogAction(number: Int, pkg: String, value: String? = null, manualConfirmed: Boolean = false) =
        applyRequestedOperation(number, pkg, value, manualConfirmed)
    suspend fun beginProfile(pkg: String, force: Boolean = false) = applySavedProfile(pkg, force)
    suspend fun prepareProfile(): OperationReport? = prepareSavedProfile()
    suspend fun profilePlan(pkg: String): List<ProfileStep> = savedProfilePlan(pkg)
    suspend fun enforceSessionLimits() = checkSessionLimits()

    internal companion object {
        const val DEFAULT_PACKAGE = "com.thapp.gamebooster.default"
        val ROOT_NUMBERS = setOf(86, 87, 89, 92, 96, 98, 99, 100, 102, 128, 140, 144, 145, 152)
        val MANUAL_NUMBERS = setOf(64, 65, 92, 98, 99, 100, 102, 128, 140, 144, 145, 152)
        val READ_ONLY_NUMBERS = setOf(75, 78)
    }
}
