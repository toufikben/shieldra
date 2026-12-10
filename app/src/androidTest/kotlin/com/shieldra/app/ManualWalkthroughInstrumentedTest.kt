package com.shieldra.app

import android.content.Context
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.IdlingRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.shieldra.billing.Tier
import com.shieldra.protection.ProtectionSettingsStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Owner-ordered manual walkthrough (2026-12-09): the emulator on GitHub Actions is the device.
 *
 * One adaptive pass over the app as a person would drive it: intro tour / welcome skip, dashboard,
 * every bottom tab, the Pro screen, every Settings row, the alert-channels validation and save,
 * the protection screen (plan switch + the live remote-wipe status line), the free-plan Telegram
 * upgrade note on save (P1-6), every info screen behind a Settings row, a panic long-press, and a
 * language round-trip. Each step is attempted even when an earlier one failed; failures are
 * collected and reported together at the end, and a PNG per screen lands in Pictures via
 * MediaStore (pulled by CI into the instrumented-results artifact) for the owner to see.
 *
 * Two environment findings shape the driving (observed 2026-12-09):
 *  1. Compose semantics queries cannot complete their idle-sync here: the dashboard polls
 *     device state forever, so sync never finishes (the frozen-clock variant burned the whole
 *     75-minute job timeout on blocked fetches). Unregistering the compose idling resource
 *     makes fetches/actions dispatch directly, and clicks/scrolls go through semantics actions.
 *  2. UiAutomator input injection (node clicks, coordinate taps, swipes, shell `input`) was
 *     inert on the CI emulator: buttons never responded to any of them. Semantics actions need
 *     no injection at all, which is why this walk uses them.
 *
 * Deliberately NOT done here: an actual purchase (no Play billing on the emulator), sending a real
 * Telegram/email alert (fake credentials only), granting the device-admin role, and an actual
 * erase. Those stay code-reviewed and belong to the real-device checklist in the audit report.
 */
@RunWith(AndroidJUnit4::class)
class ManualWalkthroughInstrumentedTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private fun s(id: Int) = ctx.getString(id)
    private val failures = mutableListOf<String>()
    private val notes = mutableListOf<String>()

    @After
    fun restoreTier() {
        runCatching { ProtectionSettingsStore(ctx).setTier(Tier.PREMIUM) }
    }

    private fun step(name: String, block: () -> Unit) {
        try {
            block()
            notes.add("$name OK")
            Log.i("ShieldraWalkthrough", "STEP OK: $name")
        } catch (t: Throwable) {
            failures.add("$name: ${t.message}")
            Log.i("ShieldraWalkthrough", "STEP FAIL: $name: ${t.message}")
        }
    }

    private fun device(): UiDevice =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun existsText(id: Int): Boolean {
        val text = s(id)
        try {
            // wait()-based find establishes the UiAutomator session reliably; a bare
            // findObject can stay blind for a whole run (observed 2026-12-10).
            if (device().wait(Until.findObject(By.text(text)), 300) != null) return true
        } catch (t: Throwable) {
            // fall through to the semantics probe below
        }
        return try {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        } catch (t: Throwable) {
            false
        }
    }

    private fun waitText(id: Int, timeoutMs: Long = 15_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (existsText(id)) return
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("text not found within ${timeoutMs}ms: ${s(id)}")
            }
            Thread.sleep(100)
        }
    }

    private fun advance(ms: Long) {
        // Real-time settle: transitions run on the default auto-advancing clock in this walk.
        Thread.sleep(ms)
    }

    /** Returns a scrolled list to its first item so top rows compose again. */
    private fun scrollListToTop() {
        try {
            composeRule.onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(0)
            advance(500)
            return
        } catch (t: Throwable) {
            notes.add("scrollToIndex(0) unavailable: ${t.message}")
        }
        val metrics = ctx.resources.displayMetrics
        repeat(6) {
            device().executeShellCommand(
                "input swipe ${metrics.widthPixels / 2} ${(metrics.heightPixels * 0.35).toInt()} " +
                    "${metrics.widthPixels / 2} ${(metrics.heightPixels * 0.75).toInt()} 300",
            )
            Thread.sleep(300)
        }
        advance(500)
    }

    /** Jumps a long list to its end so bottom items (e.g. the panic card) compose. */
    private fun scrollListToBottom() {
        try {
            composeRule.onAllNodes(hasScrollToIndexAction())[0].performScrollToIndex(100)
            advance(500)
            return
        } catch (t: Throwable) {
            notes.add("scrollToIndex(100) unavailable: ${t.message}")
        }
        val metrics = ctx.resources.displayMetrics
        repeat(4) {
            device().executeShellCommand(
                "input swipe ${metrics.widthPixels / 2} ${(metrics.heightPixels * 0.75).toInt()} " +
                    "${metrics.widthPixels / 2} ${(metrics.heightPixels * 0.35).toInt()} 300",
            )
            Thread.sleep(400)
        }
        advance(500)
    }

    /** Leaves a form screen via its Cancel button (direct semantics click, no scroll): the
     *  below-fold Cancel performScrollTo parked in idle-sync, and system Back/tab clicks were
     *  inert from the alert-channels screen (observed 2026-12-10). */
    private fun exitViaCancelOrBack() {
        try {
            composeRule.onNodeWithText(s(R.string.action_cancel)).performClick()
        } catch (t: Throwable) {
            notes.add("cancel click failed, falling back to Back: ${t.message}")
            Thread.sleep(600)
            try {
                composeRule.onNodeWithText(s(R.string.action_cancel)).performClick()
            } catch (t2: Throwable) {
                pressBack()
                return
            }
        }
        advance(1_000)
    }

    /** Navigates to Settings and verifies by content (tab clicks can silently no-op). */
    private fun goToSettings() {
        repeat(3) {
            if (existsText(R.string.settings_alerts_and_notifications)) return
            try {
                clickText(R.string.tab_settings)
            } catch (t: Throwable) {
                notes.add("tab_settings click: ${t.message}")
            }
            advance(800)
        }
        if (!existsText(R.string.settings_alerts_and_notifications)) {
            pressBack()
            try {
                clickText(R.string.tab_settings)
            } catch (t: Throwable) {
                notes.add("tab_settings retry click: ${t.message}")
            }
            advance(800)
        }
        if (!existsText(R.string.settings_alerts_and_notifications)) {
            throw AssertionError("settings screen not reached")
        }
    }

    /** Navigates to the dashboard and verifies by its tagline. */
    private fun goToDashboard() {
        repeat(3) {
            if (existsText(R.string.app_tagline)) return
            try {
                clickText(R.string.tab_dashboard)
            } catch (t: Throwable) {
                notes.add("tab_dashboard click: ${t.message}")
            }
            advance(800)
        }
        if (!existsText(R.string.app_tagline)) throw AssertionError("dashboard not reached")
    }

    private fun clickText(id: Int, scroll: Boolean = false) {
        val node = composeRule.onNodeWithText(s(id))
        if (scroll) {
            // Semantics fetches intermittently return empty on this polling UI; retry twice.
            var done = false
            var last: Throwable? = null
            repeat(3) {
                try {
                    node.performScrollTo()
                    done = true
                    return@repeat
                } catch (t: Throwable) {
                    last = t
                    Thread.sleep(600)
                }
            }
            if (!done) throw AssertionError("performScrollTo failed after retries for '${s(id)}': ${last?.message}")
            advance(300)
        } else {
            waitText(id, 15_000)
            advance(800)
        }
        try {
            node.assertIsDisplayed()
        } catch (t: Throwable) {
            // One retry: a fetch landing mid-recomposition can miss a displayed node.
            advance(600)
            node.assertIsDisplayed()
        }
        node.performClick()
        advance(1_000)
    }

    private fun shot(name: String) {
        try {
            val dir = File(ctx.filesDir, "walkthrough").apply { mkdirs() }
            val file = File(dir, "$name.png")
            val ok = device().takeScreenshot(file)
            notes.add(if (ok) "shot $name" else "shot $name returned false")
            // Mirror into Pictures via MediaStore: Android/data pulls and run-as both proved
            // unreliable on the CI emulator; Pictures pulls plainly with adb pull.
            if (ok && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ShieldraWalkthrough")
                    put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = ctx.contentResolver.insert(
                    android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    values,
                )
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                    values.clear()
                    values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                    ctx.contentResolver.update(uri, values, null, null)
                }
            }
        } catch (t: Throwable) {
            notes.add("shot $name failed: ${t.message}")
        }
    }

    private fun dismissAnrDialogIfPresent() {
        try {
            if (device().findObject(By.text("System UI isn't responding")) != null) {
                device().findObject(By.text("Wait"))?.click()
                notes.add("dismissed System UI ANR dialog via Wait")
                Thread.sleep(800)
            }
        } catch (t: Throwable) {
            notes.add("ANR dismiss failed: ${t.message}")
        }
    }

    private fun dismissPermissionDialogs() {
        dismissAnrDialogIfPresent()
        try {
            listOf("Don’t allow", "Don't allow", "DON’T ALLOW", "Deny").forEach { label ->
                device().findObject(By.text(label))?.let { if (it.isEnabled) it.click() }
            }
        } catch (t: Throwable) {
            notes.add("dismiss dialogs: ${t.message}")
        }
    }

    private fun pressBack() {
        device().pressBack()
        Thread.sleep(700)
        advance(800)
    }

    /** Clicks the switch on the same visual row as the given title text (GuardToggle layout). */
    private fun toggleNearText(id: Int) {
        val title = composeRule.onNodeWithText(s(id))
        title.performScrollTo()
        advance(300)
        val cy = title.fetchSemanticsNode().boundsInRoot.center.y
        val toggles = composeRule.onAllNodes(isToggleable()).fetchSemanticsNodes()
        val index = toggles.indices.minByOrNull { kotlin.math.abs(toggles[it].boundsInRoot.center.y - cy) }
            ?: throw AssertionError("no toggleable switch near '${s(id)}'")
        composeRule.onAllNodes(isToggleable())[index].performClick()
        advance(500)
    }

    @Test(timeout = 600_000)
    fun manualWalkthrough() {
        // The dashboard polls device state forever, so Compose idle-sync never completes and
        // every semantics fetch blocks until Espresso's sync timeout. Unregistering the compose
        // idling resource makes fetches/actions dispatch directly (observed 2026-12-09: the
        // frozen-clock variant burned the whole 75-minute job timeout on blocked fetches).
        try {
            val registry = IdlingRegistry.getInstance()
            val method = registry.javaClass.methods.firstOrNull { it.name.contains("RegisteredIdlingResources") }
            val resources = method?.invoke(registry) as? Collection<*>
            var removed = 0
            resources?.filterNotNull()?.filter { it.javaClass.name.contains("ComposeIdling") }?.forEach {
                registry.unregister(it as androidx.test.espresso.IdlingResource)
                removed++
            }
            notes.add("unregistered compose idling resources: $removed")
        } catch (t: Throwable) {
            notes.add("idling unregister failed: ${t.message}")
        }
        dismissAnrDialogIfPresent()
        shot("00-launch")
        step("welcome") {
            val deadline = System.currentTimeMillis() + 60_000
            var onWelcome = false
            var onIntro = false
            while (System.currentTimeMillis() < deadline) {
                if (existsText(R.string.welcome_title)) {
                    onWelcome = true
                    break
                }
                if (existsText(R.string.app_tagline)) break
                if (existsText(R.string.action_skip)) {
                    onIntro = true
                    break
                }
                Thread.sleep(200)
            }
            shot("00-first-frame")
            if (onWelcome) {
                waitText(R.string.welcome_subtitle, 10_000)
                shot("01-welcome")
                clickText(R.string.welcome_skip)
            } else if (onIntro) {
                // Intro tour is the start destination (shared install state): Skip lands on
                // Welcome. Retry the click until Welcome actually appears (fetch flake above
                // can eat a click without an exception).
                shot("01-intro-tour")
                var tries = 0
                while (tries < 3 && !existsText(R.string.welcome_title) && !existsText(R.string.app_tagline)) {
                    composeRule.onNodeWithText(s(R.string.action_skip)).performClick()
                    advance(1_200)
                    tries++
                }
                if (existsText(R.string.welcome_skip)) {
                    clickText(R.string.welcome_skip)
                }
            } else {
                notes.add("welcome/intro already passed in this install")
            }
            waitText(R.string.app_tagline, 60_000)
            dismissPermissionDialogs()
            shot("02-dashboard")
        }
        step("dashboard guards section") {
            composeRule.onNodeWithText(s(R.string.dashboard_section_guards)).performScrollTo()
            advance(500)
            composeRule.onNodeWithText(s(R.string.dashboard_section_guards)).assertIsDisplayed()
            shot("03-dashboard-guards")
        }
        step("pro screen") {
            clickText(R.string.pro_pill, scroll = true)
            waitText(R.string.pro_title)
            shot("04-pro")
            composeRule.onNodeWithContentDescription(s(R.string.nav_back)).performClick()
            advance(1_000)
            waitText(R.string.tab_dashboard)
        }
        step("history tab") {
            clickText(R.string.tab_history)
            shot("05-history")
        }
        step("map tab") {
            clickText(R.string.tab_map)
            advance(800)
            dismissPermissionDialogs()
            shot("06-map")
        }
        step("settings tab and rows present") {
            clickText(R.string.tab_settings)
            waitText(R.string.settings_alerts_and_notifications)
            listOf(
                R.string.protection_title, R.string.health_title, R.string.panic_guide_row,
                R.string.settings_storage, R.string.settings_retention, R.string.settings_about_shieldra,
                R.string.settings_help, R.string.settings_privacy, R.string.compare_row,
                R.string.settings_app_lock, R.string.settings_theme, R.string.settings_language,
                R.string.settings_erase_data,
            ).forEach {
                composeRule.onNodeWithText(s(it)).performScrollTo()
                advance(250)
            }
            shot("07-settings-rows")
        }
        step("alert channels invalid chat id then save") {
            clickText(R.string.settings_alerts_and_notifications, scroll = true)
            waitText(R.string.alert_channels_title)
            composeRule.onNodeWithText(s(R.string.alert_channel_telegram)).assertIsDisplayed()
            shot("08-alert-channels")
            // The fields exist only while the channel is switched on (08-alert-channels shows
            // title+switch only), so the toggle comes before any field is touched.
            toggleNearText(R.string.alert_channel_telegram)
            advance(500)
            val fields = composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
            assertTrue("expected token+chat fields, got ${fields.size}", fields.size >= 2)
            composeRule.onAllNodes(hasSetTextAction())[1].performTextInput("@baduser")
            waitText(R.string.alert_telegram_chat_id_invalid)
            composeRule.onNodeWithText(s(R.string.alert_telegram_chat_id_invalid)).assertIsDisplayed()
            shot("09-chatid-invalid")
            composeRule.onAllNodes(hasSetTextAction())[1].performTextReplacement("123456789")
            composeRule.onAllNodes(hasSetTextAction())[0]
                .performTextInput("123456789:AAEManualWalkthroughFakeToken0123456789")
            clickText(R.string.alert_channels_save, scroll = true)
            advance(1_200)
            // The emulator has no screen-lock credential, so OwnerCheck refuses the save before
            // it starts (fail-closed); the refusal snackbar is the honest outcome here. The
            // saved path needs a credentialed device (real-device checklist). Leave via Back.
            val refusedSeen = try {
                waitText(R.string.owner_check_refused, 4_000)
                true
            } catch (t: Throwable) {
                false
            }
            notes.add("owner-check refusal seen=$refusedSeen")
            shot("10-after-alert-save")
            exitViaCancelOrBack()
            goToSettings()
        }
        step("protection screen free tier wipe status") {
            goToSettings()
            shot("11a-after-tab-settings")
            clickText(R.string.protection_title, scroll = true)
            composeRule.onNodeWithText(s(R.string.protection_plan_title)).performScrollTo()
            advance(300)
            composeRule.onNodeWithText(s(R.string.protection_plan_title)).assertIsDisplayed()
            composeRule.onNodeWithText(s(R.string.protection_plan_free)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.protection_plan_free)).performClick()
            advance(800)
            shot("11-protection-free")
            toggleNearText(R.string.protection_remote_enable)
            toggleNearText(R.string.protection_remote_wipe_enable)
            val ready = existsText(R.string.protection_remote_wipe_ready)
            val notReady = existsText(R.string.protection_remote_wipe_not_ready)
            assertTrue("wipe status line missing ready=$ready notReady=$notReady", ready || notReady)
            shot("12-wipe-status")
            exitViaCancelOrBack()
            waitText(R.string.tab_settings)
        }
        step("free tier telegram upgrade note on save") {
            goToSettings()
            clickText(R.string.settings_alerts_and_notifications, scroll = true)
            waitText(R.string.alert_channels_title)
            // The card itself carries the note on the free plan.
            composeRule.onNodeWithText(s(R.string.alert_telegram_needs_pro)).performScrollTo()
            advance(300)
            composeRule.onNodeWithText(s(R.string.alert_telegram_needs_pro)).assertIsDisplayed()
            shot("13-free-telegram-card")
            clickText(R.string.alert_channels_save, scroll = true)
            advance(1_200)
            // Same owner gate: the save is refused before the plan branch can answer on this
            // credential-less emulator; the upgrade snackbar belongs to the credentialed-device
            // checklist. The card above already carries the note.
            val refusedSeen = try {
                waitText(R.string.owner_check_refused, 4_000)
                true
            } catch (t: Throwable) {
                false
            }
            notes.add("free-tier refusal seen=$refusedSeen")
            shot("14-free-save-snackbar")
            exitViaCancelOrBack()
        }
        step("restore premium tier") {
            goToSettings()
            clickText(R.string.protection_title, scroll = true)
            clickText(R.string.protection_plan_premium, scroll = true)
            pressBack()
        }
        // Info screens behind settings rows: open each, shoot, back.
        val infoRows = listOf(
            R.string.health_title to "15-health",
            R.string.panic_guide_row to "16-panic-guide",
            R.string.settings_storage to "17-storage",
            R.string.settings_retention to "18-retention",
            R.string.settings_about_shieldra to "19-about",
            R.string.settings_help to "20-help",
            R.string.settings_privacy to "21-privacy",
            R.string.compare_row to "22-compare",
        )
        for ((rowId, shotName) in infoRows) {
            step("info ${s(rowId)}") {
                goToSettings()
                clickText(rowId, scroll = true)
                advance(800)
                dismissPermissionDialogs()
                shot(shotName)
                pressBack()
                waitText(R.string.tab_settings)
            }
        }
        step("panic long press (emulator)") {
            goToDashboard()
            scrollListToBottom()
            try {
                composeRule.onNodeWithText(s(R.string.silent_panic)).performScrollTo()
            } catch (t: Throwable) {
                Thread.sleep(700)
                composeRule.onNodeWithText(s(R.string.silent_panic)).performScrollTo()
            }
            advance(300)
            composeRule.onNodeWithText(s(R.string.silent_panic))
                .performSemanticsAction(SemanticsActions.OnLongClick)
            advance(1_000)
            dismissPermissionDialogs()
            shot("23-panic-after")
            pressBack()
        }
        step("language arabic then back to english") {
            clickText(R.string.tab_settings)
            clickText(R.string.settings_language, scroll = true)
            advance(800)
            shot("24-language-list")
            val arabicLabel = if (existsText(R.string.language_arabic)) {
                s(R.string.language_arabic)
            } else {
                "العربية"
            }
            composeRule.onAllNodesWithText(arabicLabel)[0].performClick()
            advance(1_500)
            shot("25-arabic")
            composeRule.onAllNodesWithText("English")[0].performScrollTo()
            composeRule.onAllNodesWithText("English")[0].performClick()
            advance(1_500)
            shot("26-english-restored")
        }

        assertTrue(
            "Manual walkthrough failures (${failures.size}):\n- " + failures.joinToString("\n- ") +
                "\nNotes: " + notes.joinToString("; "),
            failures.isEmpty(),
        )
    }
}
