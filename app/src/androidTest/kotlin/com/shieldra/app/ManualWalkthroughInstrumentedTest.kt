package com.shieldra.app

import android.content.Context
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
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
 * collected and reported together at the end, and a PNG per screen lands in the app's internal
 * files (pulled by CI via run-as tar into the instrumented-results artifact) for the owner to see.
 *
 * Navigation goes through UiAutomator, not Compose semantics: observed on the CI emulator
 * (2026-12-09), Compose semantics queries returned no nodes for screens UiAutomator could see
 * plainly (the dashboard's continuous device polling keeps Compose idle-sync from completing),
 * while UiAutomator found the same texts immediately.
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

    private fun device(): UiDevice =
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun findTextObj(text: String) = try {
        device().findObject(By.text(text))
    } catch (t: Throwable) {
        null
    }

    private fun existsText(id: Int): Boolean = findTextObj(s(id)) != null

    private fun waitTextObj(text: String, timeoutMs: Long) =
        device().wait(Until.findObject(By.text(text)), timeoutMs)
            ?: throw AssertionError("text not found within ${timeoutMs}ms: $text")

    private fun waitText(id: Int, timeoutMs: Long = 15_000) {
        waitTextObj(s(id), timeoutMs)
    }

    private fun scrollFindText(text: String, maxSwipes: Int = 12): androidx.test.uiautomator.UiObject2 {
        // UiScrollable drives flings with proper window-update waits; the manual swipe loop
        // raced stale hierarchy snapshots on the CI emulator (observed 2026-12-09).
        try {
            val scrollable = UiScrollable(UiSelector().scrollable(true))
            if (scrollable.scrollTextIntoView(text)) {
                device().wait(Until.findObject(By.text(text)), 2_000)?.let { return it }
            }
        } catch (t: Throwable) {
            notes.add("UiScrollable failed for '$text': ${t.message}")
        }
        val metrics = ctx.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        repeat(maxSwipes + 1) {
            device().wait(Until.findObject(By.text(text)), 900)?.let { return it }
            // Short increments: a half-screen fling overshoots mid-list rows between polls.
            device().swipe(w / 2, (h * 0.65).toInt(), w / 2, (h * 0.45).toInt(), 20)
            Thread.sleep(500)
        }
        throw AssertionError("text not found after scrolling: $text")
    }

    private fun clickTextUi(text: String, scroll: Boolean) {
        val obj = if (scroll) scrollFindText(text) else waitTextObj(text, 15_000)
        // Coordinate tap: ACTION_CLICK on a bare label node is a no-op in this hierarchy.
        val b = obj.visibleBounds
        device().click(b.centerX(), b.centerY())
        Thread.sleep(700)
    }

    private fun clickText(id: Int, scroll: Boolean = false) {
        clickTextUi(s(id), scroll)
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
    }

    /** Clicks the switch on the same visual row as the given title text (GuardToggle layout). */
    private fun toggleNearText(id: Int) {
        val title = scrollFindText(s(id))
        val cy = title.visibleBounds.centerY()
        var switches = device().findObjects(By.clazz("android.widget.Switch"))
        if (switches.isEmpty()) switches = device().findObjects(By.checkable(true))
        val target = switches.minByOrNull { kotlin.math.abs(it.visibleBounds.centerY() - cy) }
            ?: throw AssertionError("no switch near '${s(id)}'")
        val tb = target.visibleBounds
        device().click(tb.centerX(), tb.centerY())
        Thread.sleep(700)
    }

    @Test
    fun manualWalkthrough() {
        shot("00-launch")
        step("welcome") {
            val welcome = device().wait(Until.findObject(By.text(s(R.string.welcome_title))), 20_000)
            if (welcome != null) {
                waitText(R.string.welcome_subtitle, 10_000)
                shot("01-welcome")
                clickText(R.string.welcome_skip)
            } else {
                // Shared install state: onboarding may already be completed, leaving the intro
                // tour (Step 1 of 5) as the start destination — walk it like a new owner would.
                val next = device().wait(Until.findObject(By.text(s(R.string.intro_action_next))), 30_000)
                if (next != null) {
                    shot("01-intro-tour")
                    repeat(6) {
                        val done = findTextObj(s(R.string.intro_action_done))
                        if (done != null) {
                            val b = done.visibleBounds
                            device().click(b.centerX(), b.centerY())
                            return@repeat
                        }
                        val nx = findTextObj(s(R.string.intro_action_next)) ?: return@repeat
                        val b = nx.visibleBounds
                        device().click(b.centerX(), b.centerY())
                        Thread.sleep(900)
                    }
                } else {
                    notes.add("welcome already passed in this install; onboarding walk skipped")
                }
            }
            waitText(R.string.app_tagline, 60_000)
            dismissPermissionDialogs()
            shot("02-dashboard")
        }
        step("dashboard guards section") {
            scrollFindText(s(R.string.dashboard_section_guards))
            shot("03-dashboard-guards")
        }
        step("pro screen") {
            clickText(R.string.pro_pill, scroll = true)
            waitText(R.string.pro_title)
            shot("04-pro")
            val back = device().findObject(By.desc(s(R.string.nav_back)))
                ?: throw AssertionError("back button not found")
            val bb = back.visibleBounds
            device().click(bb.centerX(), bb.centerY())
            Thread.sleep(700)
            waitText(R.string.tab_dashboard)
        }
        step("history tab") {
            clickText(R.string.tab_history)
            shot("05-history")
        }
        step("map tab") {
            clickText(R.string.tab_map)
            Thread.sleep(700)
            dismissPermissionDialogs()
            shot("06-map")
        }
        step("settings tab and rows present") {
            clickText(R.string.tab_settings)
            scrollFindText(s(R.string.settings_alerts_and_notifications))
            listOf(
                R.string.protection_title, R.string.health_title, R.string.panic_guide_row,
                R.string.settings_storage, R.string.settings_retention, R.string.settings_about_shieldra,
                R.string.settings_help, R.string.settings_privacy, R.string.compare_row,
                R.string.settings_app_lock, R.string.settings_theme, R.string.settings_language,
                R.string.settings_erase_data,
            ).forEach { scrollFindText(s(it)) }
            shot("07-settings-rows")
        }
        step("alert channels invalid chat id then save") {
            clickText(R.string.settings_alerts_and_notifications, scroll = true)
            waitText(R.string.alert_channels_title)
            scrollFindText(s(R.string.alert_channel_telegram))
            shot("08-alert-channels")
            val fields = device().findObjects(By.clazz("android.widget.EditText"))
            assertTrue("expected token+chat fields, got ${fields.size}", fields.size >= 2)
            fields[1].setText("@baduser")
            waitText(R.string.alert_telegram_chat_id_invalid)
            shot("09-chatid-invalid")
            fields[1].setText("123456789")
            fields[0].setText("123456789:AAEManualWalkthroughFakeToken0123456789")
            toggleNearText(R.string.alert_channel_telegram)
            clickText(R.string.alert_channels_save, scroll = true)
            waitText(R.string.tab_settings)
            val savedSeen = try {
                waitTextObj(s(R.string.alert_channels_saved), 4_000)
                true
            } catch (t: Throwable) {
                false
            }
            notes.add("saved snackbar seen=$savedSeen")
            shot("10-after-alert-save")
        }
        step("protection screen free tier wipe status") {
            clickText(R.string.protection_title, scroll = true)
            scrollFindText(s(R.string.protection_plan_title))
            clickText(R.string.protection_plan_free, scroll = true)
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
        step("free tier telegram upgrade note on save") {
            clickText(R.string.settings_alerts_and_notifications, scroll = true)
            waitText(R.string.alert_channels_title)
            // The card itself carries the note on the free plan.
            scrollFindText(s(R.string.alert_telegram_needs_pro))
            shot("13-free-telegram-card")
            clickText(R.string.alert_channels_save, scroll = true)
            waitText(R.string.tab_settings)
            waitText(R.string.alert_telegram_needs_pro, 6_000)
            shot("14-free-save-snackbar")
        }
        step("restore premium tier") {
            clickText(R.string.protection_title, scroll = true)
            clickText(R.string.protection_plan_premium, scroll = true)
            clickText(R.string.action_cancel, scroll = true)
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
                Thread.sleep(700)
                dismissPermissionDialogs()
                shot(shotName)
                pressBack()
                waitText(R.string.tab_settings)
            }
        }
        step("panic long press (emulator)") {
            clickText(R.string.tab_dashboard)
            val panic = scrollFindText(s(R.string.silent_panic))
            val pb = panic.visibleBounds
            device().swipe(pb.centerX(), pb.centerY(), pb.centerX(), pb.centerY(), 300)
            Thread.sleep(700)
            dismissPermissionDialogs()
            shot("23-panic-after")
            pressBack()
        }
        step("language arabic then back to english") {
            clickText(R.string.tab_settings)
            clickText(R.string.settings_language, scroll = true)
            Thread.sleep(700)
            shot("24-language-list")
            val arabicLabel = try {
                scrollFindText(s(R.string.language_arabic), 3)
                s(R.string.language_arabic)
            } catch (t: Throwable) {
                "العربية"
            }
            clickTextUi(arabicLabel, scroll = true)
            Thread.sleep(1_500)
            shot("25-arabic")
            clickTextUi("English", scroll = true)
            Thread.sleep(1_500)
            shot("26-english-restored")
        }

        assertTrue(
            "Manual walkthrough failures (${failures.size}):\n- " + failures.joinToString("\n- ") +
                "\nNotes: " + notes.joinToString("; "),
            failures.isEmpty(),
        )
    }
}
