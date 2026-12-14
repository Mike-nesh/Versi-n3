package com.thapp.gamebooster.ui.shell

import com.thapp.gamebooster.ui.navigation.Destination
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController

class ShellNavigator(private val navController: NavHostController) {

    private val current: String? get() = navController.currentDestination?.route

    fun back() {
        if (!navController.popBackStack()) openTopLevel(Destination.HOME.route)
    }

    fun openTopLevel(target: String) {
        if (target == current) return
        if (target == Destination.HOME.route) {
            if (!navController.popBackStack(Destination.HOME.route, inclusive = false)) {
                navController.navigate(Destination.HOME.route) { launchSingleTop = true }
            }
            return
        }
        navController.navigate(target) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun openSettings() {
        if (current != Destination.SETTINGS.route) {
            navController.navigate(Destination.SETTINGS.route) { launchSingleTop = true }
        }
    }

    fun openTool(destination: Destination) {
        val target = destination.route
        val from = current
        if (target == from) return
        navController.navigate(target) {
            if (from != null && from != Destination.TOOLS.route && from in Destination.toolsFamily) popUpTo(from) { inclusive = true }
            launchSingleTop = true
        }
    }

    fun navigate(target: Destination) {
        when {
            target.isTab -> openTopLevel(target.route)
            target == Destination.SETTINGS -> openSettings()
            current != target.route -> navController.navigate(target.route) { launchSingleTop = true }
        }
    }
}
