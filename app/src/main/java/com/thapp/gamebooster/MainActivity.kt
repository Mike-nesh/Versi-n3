package com.thapp.gamebooster

import com.thapp.gamebooster.ui.navigation.Destination
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import android.content.Intent
import com.thapp.gamebooster.engines.display.DisplayEngine
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import com.thapp.gamebooster.ads.AdsManager
import com.thapp.gamebooster.ads.RewardedAdController
import com.thapp.gamebooster.legal.LegalConsentRepository
import com.thapp.gamebooster.ui.design.layout.rememberShellLayout
import com.thapp.gamebooster.ui.settings.AppearancePreferences
import com.thapp.gamebooster.ui.shell.AppShell
import com.thapp.gamebooster.ui.theme.GameBoosterTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject
    lateinit var adsManager: AdsManager

    @Inject
    lateinit var rewardedAdController: RewardedAdController

    @Inject
    lateinit var legalConsentRepository: LegalConsentRepository

    @Inject
    lateinit var appearancePreferences: AppearancePreferences

    @Inject
    lateinit var displayEngine: DisplayEngine

    private var externalDestination by mutableStateOf<Destination?>(null)

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        rewardedAdController.attachActivity(this)
        if (savedInstanceState == null) externalDestination = destinationOf(intent)
        lifecycleScope.launch {
            legalConsentRepository.state.first { it.isCurrentVersionAccepted }
            runCatching {
                adsManager.initializeAdsSdk(this@MainActivity)
            }
        }

        lifecycleScope.launch {
            displayEngine.requestedRefreshRateHz.collect { hz ->
                val info = displayEngine.readRefreshRateInfo()
                val modeId = if (hz != null && info != null) displayEngine.findModeIdForRefreshRate(info, hz) else null
                displayEngine.applyPreferredModeToWindow(window, modeId)
            }
        }

        setContent {
            val appearance by appearancePreferences.state.collectAsStateWithLifecycle()
            LaunchedEffect(appearance.immersiveMode) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (appearance.immersiveMode) {
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
            }
            GameBoosterTheme(
                darkTheme = true,
                fontScalePercent = appearance.fontScalePercent,
                reduceAnimations = appearance.reduceAnimations,
            ) {
                val navController = rememberNavController()
                val sizeClass = calculateWindowSizeClass(this@MainActivity)
                AppShell(
                    layout = rememberShellLayout(sizeClass.widthSizeClass),
                    navController = navController,
                    externalDestination = externalDestination,
                    onExternalHandled = { externalDestination = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        externalDestination = destinationOf(intent)
    }

    private fun destinationOf(intent: Intent?): Destination? =
        Destination.entries.firstOrNull { it.name == intent?.getStringExtra(EXTRA_DESTINATION) }

    companion object {
        const val EXTRA_DESTINATION = "gamebooster.destination"
    }

    override fun onResume() {
        super.onResume()
        rewardedAdController.attachActivity(this)
    }

    override fun onDestroy() {
        rewardedAdController.detachActivity(this)
        super.onDestroy()
    }
}
