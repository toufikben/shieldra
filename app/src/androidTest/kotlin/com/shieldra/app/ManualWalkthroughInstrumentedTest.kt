package com.shieldra.app

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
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
 * One adaptive pass over the app as a person would drive it: onboarding skip, dashboard, every
 * bottom tab, the Pro screen, every Settings row, the alert-channels validation and save, the
 * protection screen (plan switch + the live remote-wipe status line), the free-plan Telegram
 * upgrade note on save (P1-6), every info screen behind a Settings row, a panic long-press, and a
 * language round-trip. Each step is attempted even when an earlier one failed; failures are
 * collected and reported together at the end, and a PNG per screen lands in the app's external
 * files (pulled by CI into the instrumented-results artifact) so the owner can see the screens.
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
        } catch (t: Throwable) {
            failures.add("$name: ${t.message}")
        }
    }

    private fun existsText(id: Int): Boolean = try {
        composeRule.onAllNodesWithText(s(id)).fetchSemanticsNodes().isNotEmpty()
    } catch (t: Throwable) {
        false
    }

    private fun waitText(id: Int, timeoutMs: Long = 10_000) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) { existsText(id) }
    }

    private fun clickText(id: Int, scroll: Boolean = false) {
        val node = composeRule.onNodeWithText(s(id))
        if (scroll) {
            node.performScrollTo()
        } else {
            waitText(id, 15_000)
        }
        node.assertIsDisplayed()
        node.performClick()
        composeRule.waitForIdle()
    }

    private fun shot(name: String) {
        try {
            val dir = File(ctx.getExternalFilesDir(null), "walkthrough").apply { mkdirs() }
            val ok = device().takeScreenshot(File(dir, "$name.png"))
            if (!ok) notes.add("shot $name returned false")
            notes.add("shot $name")
        } catch (t: Throwable) {
            notes.add("shot $name failed: ${t.message}")
        }
    }

    private fun device(): UiDevice =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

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
        composeRule.waitForIdle()
    }

    /** Clicks the switch on the same visual row as the given title text (GuardToggle layout). */
    private fun toggleNearText(id: Int) {
        composeRule.onNodeWithText(s(id)).performScrollTo()
        val title = composeRule.onNodeWithText(s(id)).fetchSemanticsNode()
        val cy = title.boundsInRoot.center.y
        val toggles = composeRule.onAllNodes(isToggleable()).fetchSemanticsNodes()
        val target = toggles.minByOrNull { kotlin.math.abs(it.boundsInRoot.center.y - cy) }
            ?: throw AssertionError("no toggleable switch near '${s(id)}'")
        val c = target.boundsInRoot.center
        device().click(c.x.toInt(), c.y.toInt())
        composeRule.waitForIdle()
    }

    @Test
    fun manualWalkthrough() {
        shot("00-launch")
        try {
            val w = device().wait(Until.findObject(By.text(s(R.string.welcome_title))), 15_000)
            val d = device().wait(Until.findObject(By.text(s(R.string.tab_dashboard))), 5_000)
            notes.add(
                "uiautomator probe welcome=${w != null} dashboardTab=${d != null} " +
                    "package=${device().currentPackageName}",
            )
        } catch (t: Throwable) {
            notes.add("uiautomator probe failed: ${t.message}")
        }
        step("welcome") {
            // First composition on a cold emulator can take far longer than a warm launch.
            composeRule.waitUntil(timeoutMillis = 60_000) {
                existsText(R.string.welcome_title) || existsText(R.string.tab_dashboard)
            }
            shot("00-first-frame")
            if (existsText(R.string.welcome_title)) {
                composeRule.onNodeWithText(s(R.string.welcome_subtitle)).assertIsDisplayed()
                shot("01-welcome")
            } else {
                // Shared install state: an earlier class may already have completed onboarding.
                notes.add("welcome already passed in this install; onboarding walk skipped")
            }
        }
        step("skip to dashboard") {
            if (existsText(R.string.welcome_skip)) {
                composeRule.onNodeWithText(s(R.string.welcome_skip)).performClick()
                composeRule.waitForIdle()
            }
            waitText(R.string.tab_dashboard, 60_000)
            dismissPermissionDialogs()
            shot("02-dashboard")
        }
        step("dashboard guards section") {
            composeRule.onNodeWithText(s(R.string.dashboard_section_guards)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.dashboard_section_guards)).assertIsDisplayed()
            shot("03-dashboard-guards")
        }
        step("pro screen") {
            composeRule.onNodeWithText(s(R.string.pro_pill)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.pro_pill)).performClick()
            composeRule.waitForIdle()
            waitText(R.string.pro_title)
            shot("04-pro")
            composeRule.onNodeWithContentDescription(s(R.string.nav_back)).performClick()
            composeRule.waitForIdle()
            waitText(R.string.tab_dashboard)
        }
        step("history tab") {
            clickText(R.string.tab_history)
            shot("05-history")
        }
        step("map tab") {
            clickText(R.string.tab_map)
            composeRule.waitForIdle()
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
            ).forEach { composeRule.onNodeWithText(s(it)).performScrollTo() }
            shot("07-settings-rows")
        }
        step("alert channels invalid chat id then save") {
            clickText(R.string.settings_alerts_and_notifications, scroll = true)
            waitText(R.string.alert_channels_title)
            composeRule.onNodeWithText(s(R.string.alert_channel_telegram)).assertIsDisplayed()
            shot("08-alert-channels")
            val fields = composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
            assertTrue("expected token+chat fields, got ${fields.size}", fields.size >= 2)
            composeRule.onAllNodes(hasSetTextAction())[1].performTextInput("@baduser")
            waitText(R.string.alert_telegram_chat_id_invalid)
            composeRule.onNodeWithText(s(R.string.alert_telegram_chat_id_invalid)).assertIsDisplayed()
            shot("09-chatid-invalid")
            composeRule.onAllNodes(hasSetTextAction())[1].performTextReplacement("123456789")
            composeRule.onAllNodes(hasSetTextAction())[0]
                .performTextInput("123456789:AAEManualWalkthroughFakeToken0123456789")
            toggleNearText(R.string.alert_channel_telegram)
            composeRule.onNodeWithText(s(R.string.alert_channels_save)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.alert_channels_save)).performClick()
            composeRule.waitForIdle()
            waitText(R.string.tab_settings)
            val savedSeen = try {
                composeRule.waitUntil(timeoutMillis = 4_000) { existsText(R.string.alert_channels_saved) }
                true
            } catch (t: Throwable) {
                false
            }
            notes.add("saved snackbar seen=$savedSeen")
            shot("10-after-alert-save")
        }
        step("protection screen free tier wipe status") {
            clickText(R.string.protection_title, scroll = true)
            composeRule.onNodeWithText(s(R.string.protection_plan_title)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.protection_plan_title)).assertIsDisplayed()
            composeRule.onNodeWithText(s(R.string.protection_plan_free)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.protection_plan_free)).performClick()
            composeRule.waitForIdle()
            shot("11-protection-free")
            toggleNearText(R.string.protection_remote_enable)
            toggleNearText(R.string.protection_remote_wipe_enable)
            val ready = existsText(R.string.protection_remote_wipe_ready)
            val notReady = existsText(R.string.protection_remote_wipe_not_ready)
            assertTrue("wipe status line missing ready=$ready notReady=$notReady", ready || notReady)
            shot("12-wipe-status")
            composeRule.onNodeWithText(s(R.string.action_cancel)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.action_cancel)).performClick()
            composeRule.waitForIdle()
            waitText(R.string.tab_settings)
        }
        step("free tier telegram upgrade note on save") {
            clickText(R.string.settings_alerts_and_notifications, scroll = true)
            waitText(R.string.alert_channels_title)
            // The card itself carries the note on the free plan.
            composeRule.onNodeWithText(s(R.string.alert_telegram_needs_pro)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.alert_telegram_needs_pro)).assertIsDisplayed()
            shot("13-free-telegram-card")
            composeRule.onNodeWithText(s(R.string.alert_channels_save)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.alert_channels_save)).performClick()
            composeRule.waitForIdle()
            waitText(R.string.tab_settings)
            composeRule.waitUntil(timeoutMillis = 6_000) { existsText(R.string.alert_telegram_needs_pro) }
            shot("14-free-save-snackbar")
        }
        step("restore premium tier") {
            clickText(R.string.protection_title, scroll = true)
            composeRule.onNodeWithText(s(R.string.protection_plan_premium)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.protection_plan_premium)).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(s(R.string.action_cancel)).performScrollTo()
            composeRule.onNodeWithText(s(R.string.action_cancel)).performClick()
            composeRule.waitForIdle()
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
                clickText(R.string.tab_settings)
                clickText(rowId, scroll = true)
                composeRule.waitForIdle()
                dismissPermissionDialogs()
                shot(shotName)
                pressBack()
                composeRule.waitForIdle()
                waitText(R.string.tab_settings)
            }
        }
        step("panic long press (emulator)") {
            clickText(R.string.tab_dashboard)
            composeRule.onNodeWithText(s(R.string.silent_panic)).performScrollTo()
            val panicNode = composeRule.onNodeWithText(s(R.string.silent_panic)).fetchSemanticsNode()
            val pc = panicNode.boundsInRoot.center
            device().swipe(pc.x.toInt(), pc.y.toInt(), pc.x.toInt(), pc.y.toInt(), 300)
            composeRule.waitForIdle()
            dismissPermissionDialogs()
            shot("23-panic-after")
            pressBack()
        }
        step("language arabic then back to english") {
            clickText(R.string.tab_settings)
            clickText(R.string.settings_language, scroll = true)
            composeRule.waitForIdle()
            shot("24-language-list")
            val arabicLabel = if (existsText(R.string.language_arabic)) s(R.string.language_arabic) else "العربية"
            composeRule.onAllNodesWithText(arabicLabel)[0].performClick()
            composeRule.waitForIdle()
            shot("25-arabic")
            composeRule.onAllNodesWithText("English")[0].performScrollTo()
            composeRule.onAllNodesWithText("English")[0].performClick()
            composeRule.waitForIdle()
            shot("26-english-restored")
        }

        assertTrue(
            "Manual walkthrough failures (${failures.size}):\n- " + failures.joinToString("\n- ") +
                "\nNotes: " + notes.joinToString("; "),
            failures.isEmpty(),
        )
    }
}
