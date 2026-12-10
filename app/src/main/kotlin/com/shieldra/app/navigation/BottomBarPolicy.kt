package com.shieldra.app.navigation

/**
 * Whether the bottom tab bar is on screen for a given route.
 *
 * Owner finding, 2026-11-28 (on the device, build 603): opening a Settings row removed the bar and the
 * screen underneath grew into its place. The bar is the owner's only persistent way between Home,
 * Location, History and Settings, so losing it on a sub-screen is losing his place, not gaining space.
 *
 * The rule is the area, not a list of routes. The route table already encodes it: every destination
 * inside the app starts with `main/`, and onboarding does not. A list would have to be edited every
 * time a screen is added, and the screen that was forgotten would be the one that drops the bar again.
 *
 * Onboarding and the tour deliberately do not show it: the tabs offer destinations the unfinished
 * setup has not produced yet, and one tap out of setup would abandon it halfway.
 */
object BottomBarPolicy {

    /** The prefix every destination inside the app's main area already uses. */
    private const val MAIN_AREA = "main/"

    /**
     * True when [route] is inside the main area. A null route means the back stack is empty, which is
     * the first composition; the bar is shown then so it does not flicker in after the first frame.
     */
    /** The tab a route belongs to, for the selected state (P2-20, owner decision 2026-12-09). */
    fun selectedTab(route: String?): BottomTab = when {
        route == null -> BottomTab.Dashboard
        route == ShieldraRoutes.DASHBOARD ||
            route == ShieldraRoutes.PRO ||
            route == ShieldraRoutes.HEALTH_CHECK -> BottomTab.Dashboard
        route == ShieldraRoutes.HISTORY || route.startsWith("main/event/") -> BottomTab.History
        route.startsWith("main/settings") -> BottomTab.Settings
        else -> BottomTab.Map
    }

    fun isVisible(route: String?): Boolean {
        if (route == null) return true
        return route.startsWith(MAIN_AREA)
    }
}
