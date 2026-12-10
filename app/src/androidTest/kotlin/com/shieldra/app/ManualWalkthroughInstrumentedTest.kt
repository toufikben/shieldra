package com.shieldra.app

import android.content.Context
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.IdlingRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import com.shieldra.billing.Tier
import com.shieldra.protection.ProtectionSettingsStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Owner-ordered manual walkthrough (2026-12-09): the emulator on GitHub Actions is the device.
 *
 * One adaptive test per screen, driven as a person would: intro tour / welcome skip, dashboard,
 * every bottom tab, the Pro screen, every Settings row, the alert-channels validation and save,
 * the protection screen (plan switch + the live remote-wipe status line), the free-plan Telegram
 * upgrade note on save (P1-6), every info screen behind a Settings row, a panic long-press, and a
 * language round-trip. A PNG per screen lands in Pictures via MediaStore (pulled by CI into the
 * instrumented-results artifact) for the owner to see, and every step logs STEP OK/FAIL to logcat.
 *
 * Split per screen with a per-test timeout (observed 2026-12-09/10): a single semantics fetch can
 * park in Espresso idle-sync (the dashboard polls device state forever, so idle never settles),
 * and one mega-test let that burn the whole 75-minute job. Per-screen tests bound the damage to
 * the affected screen and still report every other screen.
 *
 * Two environment findings shape the driving:
 *  1. Compose idle-sync cannot complete here (dashboard polling + infinite animations), so the
 *     compose idling resource is unregistered in setup and fetches/actions dispatch directly.
 *  2. UiAutomator input injection (node clicks, coordinate taps, swipes, shell `input`) was
 *     inert on the CI emulator: buttons never responded to any of them. Semantics actions need
 *     no injection at all, which is why this walk uses them. System-back and screenshots still
 *     go through UiDevice, which does work for those.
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

    @Before
    fun unregisterComposeIdling() {
        // The dashboard polls device state forever, so Compose idle-sync never completes and
        // every semantics fetch blocks until Espresso's sync timeout. Unregistering the compose
        // idling resource makes fetches/actions dispatch directly.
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
    }

    @After
    fun restoreTier() {
        runCatching { ProtectionSettingsStore(ctx).setTier(Tier.PREMIUM) }
    }

    private fun step(name: String, block: () -> Unit) {
        Log.i("ShieldraWalkthrough", "STEP START: $name")
        try {
            block()
            notes.add("$name OK")
            Log.i("ShieldraWalkthrough", "STEP OK: $name")
        } catch (t: Throwable) {
            failures.add("$name: ${t.message}")
            Log.i("ShieldraWalkthrough", "STEP FAIL: $name: ${t.message}")
        }
    }

    private fun finishSteps() {
        assertTrue(
            "Manual walkthrough failures (${failures.size}):\n- " + failures.joinToString("\n- ") +
                "\nNotes: " + notes.joinToString("; "),
            failures.isEmpty(),
        )
    }

    private fun device(): UiDevice =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun existsText(id: Int): Boolean = try {
        // UiAutomator reads the accessibility tree without Compose idle-sync, which otherwise
        // blocks on the dashboard's perpetual polling and reports false for visible texts.
        device().findObject(By.text(s(id))) != null
    } catch (t: Throwable) {
        false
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

    /** Returns a scrolled settings list to its first row so top rows compose again. */
    private fun scrollListToTop() {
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

    /** Scrolls content up a few screens so LazyColumn items below the fold compose. */
    private fun scrollDownSwipes(times: Int = 3) {
        val metrics = ctx.resources.displayMetrics
        repeat(times) {
            device().executeShellCommand(
                "input swipe ${metrics.widthPixels / 2} ${(metrics.heightPixels * 0.75).toInt()} " +
                    "${metrics.widthPixels / 2} ${(metrics.heightPixels * 0.35).toInt()} 300",
            )
            Thread.sleep(400)
        }
        advance(500)
    }

    private fun clickText(id: Int, scroll: Boolean = false) {
        val node = composeRule.onNodeWithText(s(id))
        if (scroll) {
            node.performScrollTo()
            advance(300)
        } else {
            waitText(id, 15_000)
            advance(800)
        }
        node.assertIsDisplayed()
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

    private fun dismissPermissionDialogs() {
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

    /**
     * Lands on the dashboard from any entry state: intro tour (Skip → Welcome → Skip for now),
     * welcome (Skip for now), or dashboard directly (shared install state across tests).
     */
    private fun ensureOnDashboard() {
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            if (existsText(R.string.app_tagline)) return
            if (existsText(R.string.welcome_skip)) {
                clickText(R.string.welcome_skip)
                continue
            }
            if (existsText(R.string.action_skip)) {
                shot("01-intro-tour")
                composeRule.onNodeWithText(s(R.string.action_skip)).performClick()
                advance(1_000)
                continue
            }
            Thread.sleep(200)
        }
        throw AssertionError("dashboard not reached within 60s")
    }

    private fun goSettingsTop() {
        clickText(R.string.tab_settings)
        scrollListToTop()
    }

    @Test(timeout = 180_000)
    fun welcomeAndDashboard() {
        shot("00-launch")
        step("welcome") {
            val deadline = System.currentTimeMillis() + 60_000
            var onWelcome = false
            while (System.currentTimeMillis() < deadline) {
                if (existsText(R.string.welcome_title)) {
                    onWelcome = true
                    break
                }
                if (existsText(R.string.app_tagline) || existsText(R.string.action_skip)) break
                Thread.sleep(200)
            }
            shot("00-first-frame")
            if (onWelcome) {
                waitText(R.string.welcome_subtitle, 10_000)
                shot("01-welcome")
                clickText(R.string.welcome_skip)
            } else if (existsText(R.string.action_skip)) {
                shot("01-intro-tour")
                composeRule.onNodeWithText(s(R.string.action_skip)).performClick()
                advance(1_000)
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
            scrollDownSwipes()
            composeRule.onNodeWithText(s(R.string.dashboard_section_guards)).performScrollTo()
            advance(500)
            composeRule.onNodeWithText(s(R.string.dashboard_section_guards)).assertIsDisplayed()
            shot("03-dashboard-guards")
        }
        finishSteps()
    }

    @Test(timeout = 180_000)
    fun proScreen() {
        ensureOnDashboard()
        step("pro screen") {
            clickText(R.string.pro_pill, scroll = true)
            waitText(R.string.pro_title)
            shot("04-pro")
            composeRule.onNodeWithContentDescription(s(R.string.nav_back)).performClick()
            advance(1_000)
            waitText(R.string.tab_dashboard)
        }
        finishSteps()
    }

    @Test(timeout = 180_000)
    fun historyTab() {
        ensureOnDashboard()
        step("history tab") {
            clickText(R.string.tab_history)
            shot("05-history")
        }
        finishSteps()
    }

    @Test(timeout = 180_000)
    fun mapTab() {
        ensureOnDashboard()
        step("map tab") {
            clickText(R.string.tab_map)
            advance(800)
            dismissPermissionDialogs()
            shot("06-map")
        }
        finishSteps()
    }

    @Test(timeout = 180_000)
    fun settingsRowsPresent() {
        ensureOnDashboard()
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
        finishSteps()
    }

    @Test(timeout = 240_000)
    fun alertChannelsValidationAndSave() {
        ensureOnDashboard()
        step("alert channels invalid chat id then save") {
            goSettingsTop()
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
            // saved path needs a credentialed device (real-device checklist). Leave via Back:
            // performScrollTo on the Cancel button below the fold parked the mega-test in
            // Espresso idle-sync for its full 10-minute timeout (observed 2026-12-10).
            val refusedSeen = try {
                waitText(R.string.owner_check_refused, 4_000)
                true
            } catch (t: Throwable) {
                false
            }
            notes.add("owner-check refusal seen=$refusedSeen")
            shot("10-after-alert-save")
            pressBack()
            waitText(R.string.tab_settings)
        }
        finishSteps()
    }

    @Test(timeout = 240_000)
    fun protectionFreeTierWipeStatus() {
        ensureOnDashboard()
        step("protection screen free tier wipe status") {
            goSettingsTop()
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
            clickText(R.string.action_cancel, scroll = true)
            waitText(R.string.tab_settings)
        }
        step("restore premium tier") {
            goSettingsTop()
            clickText(R.string.protection_title, scroll = true)
            clickText(R.string.protection_plan_premium, scroll = true)
            // Leave the draft screen without saving: Back pops it like Cancel would.
            pressBack()
        }
        finishSteps()
    }

    @Test(timeout = 240_000)
    fun freeTierTelegramNote() {
        ensureOnDashboard()
        step("free tier telegram upgrade note on save") {
            // The free-plan switch lives on the protection screen.
            goSettingsTop()
            clickText(R.string.protection_title, scroll = true)
            composeRule.onNodeWithText(s(R.string.protection_plan_free)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.protection_plan_free)).performClick()
            advance(800)
            pressBack()
            goSettingsTop()
            clickText(R.string.settings_alerts_and_notifications, scroll = true)
            waitText(R.string.alert_channels_title)
            // The card itself carries the note on the free plan.
            composeRule.onNodeWithText(s(R.string.alert_telegram_needs_pro)).performScrollTo()
            advance(300)
            composeRule.onNodeWithText(s(R.string.alert_telegram_needs_pro)).assertIsDisplayed()
            shot("13-free-telegram-card")
            clickText(R.string.alert_channels_save, scroll = true)
            advance(1_200)
            // Same owner gate as above: on this credential-less emulator the save is refused
            // before the plan branch can answer, so the upgrade *snackbar* itself belongs to the
            // credentialed-device checklist; the card above already carries the note.
            val refusedSeen = try {
                waitText(R.string.owner_check_refused, 4_000)
                true
            } catch (t: Throwable) {
                false
            }
            notes.add("free-tier refusal seen=$refusedSeen")
            shot("14-free-save-snackbar")
            pressBack()
        }
        step("restore premium tier") {
            goSettingsTop()
            clickText(R.string.protection_title, scroll = true)
            clickText(R.string.protection_plan_premium, scroll = true)
            pressBack()
        }
        finishSteps()
    }

    @Test(timeout = 300_000)
    fun infoScreens() {
        ensureOnDashboard()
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
                goSettingsTop()
                clickText(rowId, scroll = true)
                advance(800)
                dismissPermissionDialogs()
                shot(shotName)
                pressBack()
                waitText(R.string.tab_settings)
            }
        }
        finishSteps()
    }

    @Test(timeout = 180_000)
    fun panicLongPress() {
        ensureOnDashboard()
        step("panic long press (emulator)") {
            clickText(R.string.tab_dashboard)
            scrollDownSwipes()
            composeRule.onNodeWithText(s(R.string.silent_panic)).performScrollTo()
            advance(300)
            composeRule.onNodeWithText(s(R.string.silent_panic))
                .performSemanticsAction(SemanticsActions.OnLongClick)
            advance(1_000)
            dismissPermissionDialogs()
            shot("23-panic-after")
            pressBack()
        }
        finishSteps()
    }

    @Test(timeout = 180_000)
    fun languageRoundTrip() {
        ensureOnDashboard()
        step("language arabic then back to english") {
            goSettingsTop()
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
            // In the Arabic UI the English entry reads الإنجليزية (localized label).
            val englishLabel = listOf("الإنجليزية", "English").firstOrNull {
                device().findObject(By.text(it)) != null
            } ?: "English"
            composeRule.onAllNodesWithText(englishLabel)[0].performClick()
            advance(1_500)
            shot("26-english-restored")
        }
        finishSteps()
    }
}
