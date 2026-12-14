package com.thapp.gamebooster.ui.navigation

import androidx.annotation.StringRes
import com.thapp.gamebooster.R
import com.thapp.gamebooster.ui.design.visual.BoosterGlyph
enum class Destination(val route: String, @param:StringRes val titleRes: Int, val tabRoute: String?) {
    HOME("home", R.string.app_name, "home"),
    GAMES("games", R.string.neon_nav_games, "games"),
    NETWORK("network", R.string.neon_nav_network, "network"),
    TOOLS("tools", R.string.neon_nav_tools, "tools"),
    REWARDS("rewards", R.string.neon_nav_rewards, "rewards"),
    SETTINGS("settings", R.string.shell_title_settings, null),
    ADB("adb", R.string.shell_title_adb, "tools"),
    MONITORING("monitoring", R.string.shell_title_monitoring, "tools"),
    CATALOG("catalog", R.string.shell_title_catalog, "tools"),
    PERMISSIONS("permissions", R.string.shell_title_permissions, "tools"),
    DIAGNOSTICS("diagnostics", R.string.shell_title_diagnostics, "tools");

    val isTab: Boolean get() = route == tabRoute

    companion object {
        fun from(route: String?): Destination? = entries.firstOrNull { it.route == route }
        val toolsFamily: Set<String> = entries.filter { it.tabRoute == TOOLS.route }.map { it.route }.toSet()
    }
}

enum class BottomNavItem(val route: String, @param:StringRes val labelRes: Int, val glyph: BoosterGlyph) {
    HOME(Destination.HOME.route, R.string.neon_nav_home, BoosterGlyph.HOME),
    GAMES(Destination.GAMES.route, R.string.neon_nav_games, BoosterGlyph.GAME),
    NETWORK(Destination.NETWORK.route, R.string.neon_nav_network, BoosterGlyph.SHIELD),
    TOOLS(Destination.TOOLS.route, R.string.neon_nav_tools, BoosterGlyph.GRID),
    REWARDS(Destination.REWARDS.route, R.string.neon_nav_rewards, BoosterGlyph.GIFT),
}
