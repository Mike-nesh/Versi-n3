package com.thapp.gamebooster.ui.shell

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.thapp.gamebooster.ui.design.layout.LocalGbWindow
import com.thapp.gamebooster.ui.design.layout.ShellLayout
import com.thapp.gamebooster.ui.design.visual.GbBackground
import com.thapp.gamebooster.ui.design.layout.LocalDeviceProfile
import com.thapp.gamebooster.ui.design.layout.rememberDeviceProfile
import com.thapp.gamebooster.ui.legal.PrivacyTermsDialog
import com.thapp.gamebooster.ui.tools.ToolsPane
import com.thapp.gamebooster.ui.navigation.AppNavGraph
import com.thapp.gamebooster.ui.navigation.Destination
import com.thapp.gamebooster.ui.theme.CyberCardBorder
import com.thapp.gamebooster.ui.theme.LocalReduceAnimations

@Composable
@Suppress("FunctionNaming")
fun AppShell(
    layout: ShellLayout,
    navController: NavHostController,
    externalDestination: Destination? = null,
    onExternalHandled: () -> Unit = {},
    viewModel: ShellViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val entry by navController.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: Destination.HOME.route
    val navigator = remember(navController) { ShellNavigator(navController) }
    val graphReady = entry != null
    LaunchedEffect(externalDestination, graphReady) {
        if (graphReady && externalDestination != null) {
            navigator.navigate(externalDestination)
            onExternalHandled()
        }
    }
    val baseProfile = rememberDeviceProfile()
    val reduceMotion = baseProfile.reduceMotion || LocalReduceAnimations.current
    val profile = remember(baseProfile, reduceMotion) { baseProfile.copy(reduceMotion = reduceMotion) }
    val context = LocalContext.current
    val showToolsPane = layout.twoPane && route in Destination.toolsFamily
    val spec = TopBarSpec(
        titleRes = (Destination.from(route) ?: Destination.HOME).titleRes,
        isHome = route == Destination.HOME.route,
        settingsSelected = route == Destination.SETTINGS.route,
    )
    val selected = Destination.from(route)?.tabRoute

    CompositionLocalProvider(
        LocalDeviceProfile provides profile,
        LocalGbWindow provides layout.window,
    ) {
        GbBackground {
            var barPx by remember { mutableIntStateOf(0) }
            val barHeight = with(LocalDensity.current) { barPx.toDp() }
            Row(Modifier.fillMaxSize()) {
                if (layout.useRail) ShellRail(selected, navigator::openTopLevel)
                val railSide = if (layout.useRail) WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Start) else WindowInsets(0)
                Column(Modifier.weight(1f).fillMaxHeight().consumeWindowInsets(railSide)) {
                    ShellTopBar(spec, state, TopBarActions(navigator::back, navigator::openSettings))
                    val contentInsets = if (layout.useRail) {
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    } else {
                        Modifier.consumeWindowInsets(PaddingValues(bottom = barHeight)).imePadding()
                    }
                    Row(
                        Modifier.weight(1f).fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.End))
                            .then(contentInsets),
                    ) {
                        if (showToolsPane) {
                            ToolsPane(route, navigator::openTool)
                            Box(Modifier.fillMaxHeight().width(1.dp).background(CyberCardBorder))
                        }
                        AppNavGraph(
                            navController = navController,
                            twoPane = layout.twoPane,
                            reduceMotion = profile.reduceMotion,
                            onNavigate = navigator::navigate,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                    if (!layout.useRail) ShellBottomBar(
                        selected,
                        navigator::openTopLevel,
                        Modifier.onSizeChanged { barPx = it.height },
                    )
                }
            }
            if (!state.legalState.isCurrentVersionAccepted) {
                PrivacyTermsDialog(
                    legalState = state.legalState,
                    mandatoryGate = true,
                    onAccept = { viewModel.onIntent(ShellContract.Intent.AcceptLegalTerms) },
                    onDecline = { (context as? Activity)?.finish() },
                    onDismiss = {},
                )
            }
        }
    }
}
