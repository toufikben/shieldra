package com.shieldra.app.docs

import com.shieldra.app.navigation.IntroCards
import java.io.File

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner order 2026-11-28, second pass. Three things must be true at once:
 *
 * 1. **The first launch shows no notification screen.** It used to walk the owner through a
 *    permissions page and then a notification setup page before the protection step. That was a
 *    second setup screen about one Android switch, and the owner asked for it to be deleted. The
 *    switch still exists: its line lives with Alerts & notifications in Settings, where the owner
 *    can find it later, and nowhere in the first-run path.
 * 2. **The tour is explanation pages with no duplicated feature.** The Location tab owns safe zones
 *    (the switch, the count, the add/remove controls). A tour page may name the idea in one sentence
 *    so the owner understands the guards, but may not repeat the feature's own name and its settings
 *    row again. Saying the same thing twice in two places is what makes an owner lose track of where
 *    a setting lives.
 * 3. **Every claim in those pages still matches the code.** The grouped pages are pinned in
 *    [IntroCardsTruthTest]; this test pins only the *placement* decisions above.
 */
class FirstRunClarityTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private fun source(relative: String): String = File(root, "app/src/main/kotlin/$relative").readText()

    private fun resource(relative: String): String = File(root, "app/src/main/res/$relative/strings.xml").readText()

    private fun stringValue(name: String, relative: String): String? =
        Regex("<string name=\"$name\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .find(resource(relative))?.groupValues?.get(1)

    private val navHost by lazy { source("com/shieldra/app/navigation/ShieldraNavHost.kt") }
    private val welcomeStep by lazy {
        val start = navHost.indexOf("composable(ShieldraRoutes.ONBOARDING_WELCOME)")
        val end = navHost.indexOf("composable(ShieldraRoutes.ONBOARDING_PROTECTION)")
        navHost.substring(start, end)
    }
    private val settingsContent by lazy { source("com/shieldra/app/presentation/settings/SettingsContent.kt") }

    @Test
    fun first_launch_goes_from_welcome_straight_to_the_protection_step() {
        assertTrue(
            welcomeStep.contains("ShieldraRoutes.ONBOARDING_PROTECTION"),
            "the welcome screen no longer leads to setup, so this finding must be re-measured",
        )
        assertFalse(
            welcomeStep.contains("ShieldraRoutes.ONBOARDING_PERMISSIONS"),
            "a notification permissions page is still part of first launch",
        )
        assertFalse(
            welcomeStep.contains("ShieldraRoutes.ONBOARDING_NOTIFICATIONS"),
            "a notification setup page is still part of first launch",
        )
        assertFalse(
            welcomeStep.contains("NotificationSetupScreen("),
            "the notification setup screen still renders during first launch",
        )
    }

    @Test
    fun the_notification_permission_stays_in_the_alerts_screen_in_settings() {
        // One home for the switch. Alerts & notifications already carries the permission card; the
        // Settings row is its entry point, and the deleted first-run screens may not come back.
        val alerts = source("com/shieldra/app/presentation/screen/settings/AlertChannelsScreen.kt")
        assertTrue(
            alerts.contains("NotificationPermissionCard("),
            "the alerts screen no longer carries the notification permission, so deleting the setup " +
                "screen would leave the owner with no way to grant it",
        )
        assertTrue(
            settingsContent.contains("ALERT_CHANNELS_ROW_ID"),
            "the alerts row is gone from Settings, so the permission has no entry point",
        )
        assertTrue(
            settingsContent.contains("R.string.settings_alerts_and_notifications"),
            "the row is not named Alerts & notifications, which is where the owner will look for it",
        )
    }

    @Test
    fun the_deleted_onboarding_routes_have_no_live_destination() {
        // Keeping a route makes the dead screen one import away from coming back on the next change.
        val routes = source("com/shieldra/app/navigation/ShieldraRoutes.kt")
        assertFalse(
            routes.contains("ONBOARDING_PERMISSIONS") || routes.contains("ONBOARDING_NOTIFICATIONS"),
            "routes for the deleted notification steps are still declared",
        )
        assertFalse(
            navHost.contains("ONBOARDING_PERMISSIONS") || navHost.contains("ONBOARDING_NOTIFICATIONS"),
            "the navigation host still composes a deleted notification step",
        )
    }

    @Test
    fun the_notification_reason_is_stated_in_the_alerts_screen_not_in_first_run() {
        // The old first-run reason said the permission would be asked "on the next screen", which was
        // a promise about a screen the owner now never sees. One sentence, in the place that asks.
        for (locale in listOf("values", "values-ar")) {
            assertFalse(
                stringValue("onboarding_notification_reason", locale)?.isNotBlank() == true,
                "$locale still holds onboarding_notification_reason, a claim about the deleted step",
            )
        }
        val reason = stringValue("permission_notification_reason", "values").orEmpty()
        assertTrue(
            reason.contains("events are recorded either way"),
            "the surviving notification sentence no longer says what happens when permission is refused",
        )
    }

    @Test
    fun safe_zones_have_one_home_and_the_tour_does_not_rename_it_as_a_feature() {
        // The Map tab owns the switch, the count and the add/remove controls; Settings offers one row
        // that goes there. The tour may explain the idea in the snatch sentence, but must not add a
        // separate "safe zones" feature to its list — that is the duplicate the owner saw.
        assertFalse(
            IntroCards.features.contains("safe_zones"),
            "the tour still lists safe zones as a separate feature, beside the Map tab and the Settings row",
        )
        val mapScreen = source("com/shieldra/app/presentation/screen/map/MapScreen.kt")
        assertTrue(
            mapScreen.contains("R.string.safe_zones_enable"),
            "the Map tab no longer names the safe-zone switch, so there is no single home for it",
        )
        assertFalse(
            settingsContent.contains("SAFE_ZONES_ROW_ID"),
            "the Settings row sends the owner to the Map tab for a setting that lives there; the " +
                "duplicate row has no control of its own and only confuses where the switch lives",
        )
        // One sentence inside the snatch page is explanation, not a second feature: the page says what
        // a safe zone does, but does not send the owner to a second list of the same controls.
        val body = stringValue("intro_snatch_body", "values").orEmpty()
        assertTrue(body.contains("safe zone"), "the snatch page no longer explains why the guards go quiet")
        assertFalse(
            body.contains("Settings") || body.contains("Map tab"),
            "the tour points the owner to a second place for safe zones instead of leaving one home",
        )
    }

    @Test
    fun the_five_explanation_pages_remain_distinct() {
        // The owner asked for grouped pages, but grouping must not collapse into one long page: each
        // essential idea gets its own title, and the erase stays alone.
        assertEquals(5, IntroCards.pages.size, "the five explanation pages were changed")
        assertEquals(
            listOf("guards", "snatch", "evidence", "control", "wipe"),
            IntroCards.pages.map { it.key },
        )
        assertEquals(listOf("wipe"), IntroCards.pages.last().covers)
    }
}
