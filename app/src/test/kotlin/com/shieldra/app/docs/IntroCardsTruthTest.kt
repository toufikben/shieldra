package com.shieldra.app.docs

import com.shieldra.app.navigation.IntroCards
import com.shieldra.app.navigation.OnboardingState
import com.shieldra.app.navigation.ShieldraRoutes
import com.shieldra.protection.CountdownDeadline
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * P4-22 (owner order 2026-11-26), revised by the owner on 2026-11-28: explanation **pages** at the start
 * of the app, not one card per feature.
 *
 * The owner's revision: the pages must explain the essential functions clearly and simply, and two
 * short features may share a page when they are short or belong together. Twelve one-feature cards made
 * a tour an owner would skip, which defeats the purpose of explaining anything.
 *
 * Two things are being pinned here, and they are different in kind:
 *
 * 1. **The flow and the coverage.** The pages come after the owner has finished setup, one tap skips
 *    them, and a completed set is recorded so a phone that already holds real evidence is not shown the
 *    tour again on every cold start. Coverage is asserted twice over: the pages must name exactly the
 *    features the owner named, in his order, and no feature may be dropped by grouping.
 * 2. **The claims.** A page that describes the app is a promise printed on the screen the owner opens
 *    first, so every number in it is read out of the code that enforces it: the siren's two-minute cap,
 *    the wipe's ten-minute window, the thirty-day evidence retention, the two-attempt lock threshold.
 *    A page that says "rings until you stop it" when the siren stops by itself is the class of defect
 *    the audit rounds keep finding.
 *
 * The countdown is pinned here too, because the owner asked for it by name and by its list of
 * intervals: every interval he listed must be one the screen offers, and the list must stay ordered and
 * within the floor the deadline enforces.
 */
class IntroCardsTruthTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private fun source(relative: String): String =
        File(root, "app/src/main/kotlin/$relative").let { if (it.isFile) it.readText() else "" }

    private fun resource(relative: String): String =
        File(root, "app/src/main/res/$relative/strings.xml").let { if (it.isFile) it.readText() else "" }

    private fun stringValue(name: String, relative: String): String? {
        val match = Regex("<string name=\"$name\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .find(resource(relative))
        return match?.groupValues?.get(1)
    }

    private val introScreen: String by lazy { source("com/shieldra/app/presentation/screen/onboarding/IntroScreen.kt") }
    private val navHost: String by lazy { source("com/shieldra/app/navigation/ShieldraNavHost.kt") }
    private val mainActivity: String by lazy { source("com/shieldra/app/MainActivity.kt") }

    /**
     * The owner's list, in his order (2026-11-26), revised 2026-11-28: safe zones are no longer a
     * separate tour feature. The Map tab owns the switch and the count, and the Settings row only
     * links there; the snatch page explains the idea in one sentence instead of pointing to a second
     * list of the same controls. No page may add to this list or drop from it.
     */
    private val ownerFeatures = listOf(
        "lock", "motion", "sim", "battery", "snatch",
        "evidence", "delivery", "remote", "siren", "tracking", "wipe",
    )

    @Test
    fun p4_22_every_named_feature_is_explained_once_in_the_owner_order() {
        assertEquals(
            ownerFeatures,
            IntroCards.features,
            "the pages must explain every feature the owner named, once each, in the order he named them; " +
                "grouping two features into a page must not drop a third",
        )
    }

    @Test
    fun p4_22_a_short_page_explains_two_related_features_together() {
        // The owner's revision, made checkable: the tour is pages, not one card per feature, so at least
        // one page must carry two features — otherwise the revision was applied in name only and the
        // owner is still paging through twelve screens.
        assertTrue(
            IntroCards.pages.size < IntroCards.features.size,
            "every feature still has its own page (${IntroCards.pages.size} pages for " +
                "${IntroCards.features.size} features), so the owner's revision to grouped pages was not applied",
        )
        assertTrue(
            IntroCards.pages.any { it.covers.size >= 2 },
            "no page explains two features together, so short features were not merged as the owner asked",
        )
    }

    @Test
    fun p4_22_the_irreversible_action_stands_on_its_own_page() {
        // The wipe is the one action that cannot be undone. It may share a page with nothing, because a
        // page is what an owner reads before he decides whether to keep the switch on.
        val wipe = IntroCards.pages.firstOrNull { "wipe" in it.covers }
            ?: error("no page explains the remote wipe")
        assertEquals(
            listOf("wipe"),
            wipe.covers,
            "the remote wipe shares a page with ${wipe.covers - "wipe"}, so the one irreversible action is " +
                "explained beside something harmless",
        )
    }

    @Test
    fun p4_22_each_page_has_a_title_and_a_body_in_both_locales() {
        for (page in IntroCards.pages) {
            for (locale in listOf("values", "values-ar")) {
                for (suffix in listOf("title", "body")) {
                    val name = "intro_${page.key}_$suffix"
                    val value = stringValue(name, locale)
                    assertTrue(
                        !value.isNullOrBlank(),
                        "$locale has no $name, so the page renders a blank line for an owner reading that language",
                    )
                }
            }
        }
    }

    @Test
    fun p4_22_the_screen_references_the_resources_the_pages_name() {
        // The page list holds resource ids, so a key and its strings can drift apart without a compile
        // error. This is the join: every key the model names must be the resource the screen reads.
        for (page in IntroCards.pages) {
            for (suffix in listOf("title", "body")) {
                val name = "intro_${page.key}_$suffix"
                assertTrue(
                    introScreen.contains("R.string.$name"),
                    "IntroScreen does not read $name, so that page's $suffix is never shown",
                )
            }
        }
    }

    @Test
    fun p4_22_the_pages_come_before_setup_and_lead_into_it() {
        // Owner order 2026-11-29: "صفحات بداية شرح مختصر" — the pages are the first thing the owner
        // sees, and finishing or skipping them leads to setup, not the other way round.
        assertEquals(
            ShieldraRoutes.ONBOARDING_INTRO,
            OnboardingState.startDestination(onboardingCompleted = false, introCardsSeen = false),
            "a first run must open the explanation pages before any switch is shown",
        )
        assertEquals(
            ShieldraRoutes.ONBOARDING_WELCOME,
            OnboardingState.startDestination(onboardingCompleted = false, introCardsSeen = true),
            "an owner who already saw the pages must open setup directly",
        )
        assertEquals(
            ShieldraRoutes.DASHBOARD,
            OnboardingState.startDestination(onboardingCompleted = true, introCardsSeen = true),
            "a finished setup and a seen tour must not reopen either",
        )
    }

    @Test
    fun p4_22_finishing_setup_leads_to_the_app_not_to_the_pages() {
        val protection = navHost.indexOf("composable(ShieldraRoutes.ONBOARDING_PROTECTION)")
        assertTrue(protection > 0, "the setup step is gone, so this finding must be re-measured")
        val intro = navHost.indexOf("composable(ShieldraRoutes.ONBOARDING_INTRO)")
        assertTrue(intro > 0, "the tour is gone, so there is nothing to put before setup")
        val step = navHost.substring(protection, intro)
        assertTrue(
            step.contains("ShieldraRoutes.DASHBOARD"),
            "finishing setup still jumps back to the pages instead of opening the app",
        )
        val tour = navHost.substring(intro)
        assertTrue(
            tour.contains("ShieldraRoutes.ONBOARDING_WELCOME"),
            "the last page no longer leads to setup, so skipping the pages strands the owner",
        )
    }

    @Test
    fun p4_22_one_tap_skips_the_tour() {
        // The tour has exactly one exit — the same one the last page uses — and it is offered as a
        // labelled control from the first page on. Asserting on the label and its variant rather than on
        // a parameter name keeps the claim about what the owner sees: a Skip button beside Next.
        assertTrue(
            introScreen.contains("R.string.action_skip"),
            "the tour offers no skip, so an owner who already knows the app must page through it to get in",
        )
        assertTrue(
            Regex("""text\s*=\s*stringResource\(R\.string\.action_skip\)[\s\S]{0,200}?ShieldraButtonVariant\.Ghost""")
                .containsMatchIn(introScreen),
            "the skip is not a ghost button beside the primary action, so it competes with Next instead of " +
                "standing beside it",
        )
    }

    @Test
    fun p4_22_finishing_the_tour_records_it() {
        assertTrue(
            mainActivity.contains("IntroCardsRecord"),
            "the tour's completion is not recorded, so every cold start shows it again on a phone that " +
                "already holds real evidence",
        )
        assertTrue(
            navHost.contains("onIntroCardsSeen"),
            "the navigation host never reports a finished tour, so nothing can record it",
        )
    }

    @Test
    fun p4_22_the_siren_is_described_with_its_cap() {
        for ((locale, marker) in listOf("values" to "2 min", "values-ar" to "دقيقت")) {
            val body = stringValue("intro_control_body", locale).orEmpty()
            assertTrue(
                body.contains(marker),
                "$locale: the control page does not name the two-minute siren cap the code enforces, so it " +
                    "promises a siren that never stops: $body",
            )
        }
    }

    @Test
    fun p4_22_the_wipe_page_names_its_window() {
        for ((locale, marker) in listOf("values" to "10 min", "values-ar" to "عشر دقائق")) {
            val body = stringValue("intro_wipe_body", locale).orEmpty()
            assertTrue(
                body.contains(marker),
                "$locale: the wipe page does not name the ten-minute confirmation window: $body",
            )
        }
    }

    @Test
    fun p4_22_the_evidence_page_names_the_retention() {
        for ((locale, marker) in listOf("values" to "30 days", "values-ar" to "30 يوماً")) {
            val body = stringValue("intro_evidence_body", locale).orEmpty()
            assertTrue(
                body.contains(marker),
                "$locale: the evidence page does not name the default retention: $body",
            )
        }
    }

    @Test
    fun p4_22_the_guards_page_names_the_lock_threshold() {
        // The page states the threshold the code enforces. The Arabic wording is "محاولتين" (two
        // attempts) rather than the numeral, because that is how the sentence reads naturally; the
        // assertion is on the number being stated, not on one particular spelling of it.
        for ((locale, marker) in listOf("values" to "2 attempts", "values-ar" to "محاولتين")) {
            val body = stringValue("intro_guards_body", locale).orEmpty()
            assertTrue(
                body.contains(marker),
                "$locale: the guards page does not name the failed-attempt threshold the code enforces: $body",
            )
        }
        // And the number itself is the constant, not a copy of it that can drift: the counter the lock
        // guard reads must still say two, or the page is describing a threshold the app no longer has.
        val counter = source("com/shieldra/protection/FailedUnlockCounter.kt")
        assertTrue(
            Regex("""const val DEFAULT_THRESHOLD\s*=\s*2\b""").containsMatchIn(counter),
            "the lock threshold is no longer 2, so the guards page states a number the code does not enforce",
        )
    }

    @Test
    fun p4_22_the_control_page_names_the_commands_that_exist() {
        val body = stringValue("intro_control_body", "values").orEmpty()
        val poller = source("com/shieldra/protection/RemoteCommandPoller.kt")
        for (command in listOf("/locate", "/status", "/photo", "/alarm")) {
            assertTrue(body.contains(command), "the control page omits $command")
            assertTrue(poller.contains("\"$command\""), "the control page promises $command, which no command handles")
        }
    }

    @Test
    fun p4_22_the_tour_is_not_part_of_the_onboarding_flow_it_follows() {
        // A finished setup may never restart onboarding, and the tour must not be mistaken for a step
        // that has to be completed to reach the app.
        assertNotEquals(
            ShieldraRoutes.ONBOARDING_WELCOME,
            OnboardingState.startDestination(onboardingCompleted = true, introCardsSeen = false),
        )
    }

    /**
     * The owner's list of periodic-signal intervals, in his own words (2026-11-28): thirty minutes, one
     * hour, two, four, six, twelve hours, one day, two days, three days. Every one of them must be a
     * choice the screen offers, or the feature he asked for is only partly there.
     */
    @Test
    fun p4_28_every_interval_the_owner_listed_is_offered() {
        val minute = 60_000L
        val hour = 60 * minute
        val day = 24 * hour
        val wanted = listOf(
            30 * minute to "30 minutes",
            hour to "1 hour",
            2 * hour to "2 hours",
            4 * hour to "4 hours",
            6 * hour to "6 hours",
            12 * hour to "12 hours",
            day to "1 day",
            2 * day to "2 days",
            3 * day to "3 days",
        )
        for ((ms, name) in wanted) {
            assertTrue(
                ms in CountdownDeadline.PRESETS_MS,
                "the periodic signal cannot be set to $name, which the owner listed: ${CountdownDeadline.PRESETS_MS}",
            )
        }
    }

    @Test
    fun p4_28_the_intervals_stay_ordered_and_above_the_floor() {
        val presets = CountdownDeadline.PRESETS_MS
        assertEquals(presets.sorted(), presets, "the offered intervals are not in ascending order")
        assertEquals(presets.distinct(), presets, "an interval is offered twice")
        assertTrue(
            presets.all { it >= CountdownDeadline.MIN_DURATION_MS },
            "an offered interval is below the floor the deadline enforces, so the screen would show a " +
                "choice that silently becomes something else",
        )
    }
}
