package com.shieldra.app.navigation

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner finding, 2026-11-28 (on the device, build 603): pressing a Settings row made the bottom bar
 * vanish, and the screen underneath jumped to fill the space. He asked for the bar to stay.
 *
 * The old rule was `currentRoute in BottomTab.routes`, which is true for exactly four destinations.
 * Every sub-screen behind a tab — alert channels, protection setup, storage, retention, the panic
 * guide, an event detail — therefore dropped the bar, so the owner lost the only persistent way back
 * to Home, Location, History and Settings, and the content resized under his finger.
 *
 * The rule now: the bar belongs to the app's main area. Anything under `main/` keeps it; onboarding
 * and the tour never show it, because the owner is not inside the app yet and a tab bar there would
 * offer destinations the setup has not finished producing.
 */
class BottomBarPersistenceTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private val navHost: String by lazy {
        File(root, "app/src/main/kotlin/com/shieldra/app/navigation/ShieldraNavHost.kt").readText()
    }

    @Test
    fun the_four_tabs_keep_the_bar() {
        for (tab in BottomTab.entries) {
            assertTrue(
                BottomBarPolicy.isVisible(tab.route),
                "${tab.name} lost the bottom bar, so the owner cannot leave the tab he is on",
            )
        }
    }

    @Test
    fun a_settings_sub_screen_keeps_the_bar() {
        // The exact case the owner photographed: pressing a Settings row must not remove the bar.
        for (route in listOf(
            ShieldraRoutes.ALERT_CHANNELS,
            ShieldraRoutes.NOTIFICATION_SETUP,
            ShieldraRoutes.PROTECTION_SETUP,
            ShieldraRoutes.STORAGE_INFO,
            ShieldraRoutes.RETENTION_INFO,
            ShieldraRoutes.ABOUT_INFO,
            ShieldraRoutes.HELP_INFO,
            ShieldraRoutes.PRIVACY_INFO,
            ShieldraRoutes.PANIC_GUIDE,
            ShieldraRoutes.SURVIVAL_GUIDE,
            ShieldraRoutes.PLATFORM_COMPARISON,
            ShieldraRoutes.HEALTH_CHECK,
        )) {
            assertTrue(
                BottomBarPolicy.isVisible(route),
                "$route drops the bottom bar, so the content jumps and the owner loses his way back",
            )
        }
    }

    @Test
    fun an_event_detail_keeps_the_bar() {
        assertTrue(
            BottomBarPolicy.isVisible(ShieldraRoutes.eventDetail("abc")),
            "an opened event drops the bar, so History has no persistent way back to the other tabs",
        )
    }

    @Test
    fun onboarding_and_the_tour_never_show_the_bar() {
        // The bar offers Home/Location/History/Settings. During setup none of those exist yet, and a
        // tab that navigates out of the flow would abandon an unfinished setup.
        for (route in listOf(
            ShieldraRoutes.ONBOARDING_WELCOME,
            ShieldraRoutes.ONBOARDING_PROTECTION,
            ShieldraRoutes.ONBOARDING_INTRO,
        )) {
            assertFalse(
                BottomBarPolicy.isVisible(route),
                "$route shows the bottom bar during first run, so a tab can abandon setup halfway",
            )
        }
    }

    @Test
    fun no_route_is_shown_by_a_rule_the_host_does_not_use() {
        // The host must read the policy, not re-derive the old four-route rule. A second copy of the
        // rule is how the bar silently disappears again on the next screen someone adds.
        assertTrue(
            navHost.contains("BottomBarPolicy.isVisible"),
            "the navigation host does not read BottomBarPolicy, so the bar's visibility is decided twice",
        )
        assertFalse(
            Regex("""val showBottomBar\s*=\s*currentRoute in BottomTab""").containsMatchIn(navHost),
            "the host still computes the bar from the four tab routes alone",
        )
    }

    @Test
    fun the_policy_is_about_the_main_area_not_a_list_that_can_go_stale() {
        // A hand-maintained list of sub-screens is what broke: every new screen would have to be added
        // or it would drop the bar. The rule is the `main/` prefix the route table already uses.
        assertEquals(
            true,
            BottomBarPolicy.isVisible("main/something/new"),
            "a new main-area screen drops the bar until someone remembers to list it",
        )
    }

    @Test
    fun pressing_the_active_tab_returns_to_that_tabs_top_screen() {
        // Owner finding 2026-11-30: deep inside Settings, tapping Settings again did nothing. He had
        // to tap another tab or the phone's back button. A tab that is already selected must still
        // answer by returning to its own top screen.
        assertTrue(
            Regex(
                """if \(currentRoute == tab\.route\)[\s\S]{0,200}?popBackStack\(tab\.route,\s*inclusive\s*=\s*false\)""",
            ).containsMatchIn(navHost),
            "the active tab has no branch that pops its own branch back to the top screen",
        )
    }

    @Test
    fun sub_screens_select_their_area_tab() {
        // P2-20 (owner decision 2026-12-09): sub-screens highlight the tab they belong to.
        assertEquals(BottomTab.Settings, BottomBarPolicy.selectedTab(ShieldraRoutes.ALERT_CHANNELS))
        assertEquals(BottomTab.Settings, BottomBarPolicy.selectedTab(ShieldraRoutes.PROTECTION_SETUP))
        assertEquals(BottomTab.History, BottomBarPolicy.selectedTab(ShieldraRoutes.eventDetail("abc")))
        assertEquals(BottomTab.Dashboard, BottomBarPolicy.selectedTab(ShieldraRoutes.PRO))
        assertEquals(BottomTab.Dashboard, BottomBarPolicy.selectedTab(ShieldraRoutes.HEALTH_CHECK))
        assertEquals(BottomTab.Map, BottomBarPolicy.selectedTab(ShieldraRoutes.MAP))
        assertEquals(BottomTab.Dashboard, BottomBarPolicy.selectedTab(null))
    }
}
