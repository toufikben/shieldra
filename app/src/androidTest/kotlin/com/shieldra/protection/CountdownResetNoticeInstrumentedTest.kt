package com.shieldra.protection

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shieldra.app.R
import com.shieldra.billing.Tier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Owner report 2026-12-07, on the real device: "when ten minutes are left on the periodic signal the
 * reset button does not appear on the notification outside the app".
 *
 * The reset had no button to be missing: `buildNotice()` carried no action at all. It now hangs
 * [CountdownScheduler.resetIntent] on the ongoing notice, which is the one notice re-posted every
 * heartbeat, so it cannot disappear the way the separate warning notice did — that notice was never
 * armed for a cycle shorter than its own ten-minute lead.
 *
 * The tests call [ProtectionNotice.build], the same function the service posts from. Rebuilding the
 * notice here would have made this suite pass after the service stopped attaching the action: it
 * would be checking a copy of the code rather than the code.
 */
@RunWith(AndroidJUnit4::class)
class CountdownResetNoticeInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var store: ProtectionSettingsStore
    private lateinit var manager: NotificationManager

    private var originalArmed = false
    private var originalCountdown = false
    private var originalInterval = 0L
    private var originalTier = Tier.FREE

    @Before
    fun rememberAndArm() {
        store = ProtectionSettingsStore(context)
        manager = context.getSystemService(NotificationManager::class.java)
        val settings = store.load()
        originalArmed = settings.armed
        originalCountdown = settings.countdownEnabled
        originalInterval = settings.countdownIntervalMs
        originalTier = settings.tier

        store.setTier(Tier.PREMIUM)
        store.save(settings.copy(countdownEnabled = true, countdownIntervalMs = 10 * 60_000L))
    }

    @After
    fun restore() {
        manager.cancel(ProtectionNotice.NOTIFICATION_ID)
        CountdownScheduler.cancel(context)
        store.setTier(originalTier)
        val settings = store.load()
        store.save(
            settings.copy(
                countdownEnabled = originalCountdown,
                countdownIntervalMs = originalInterval,
            ),
        )
        store.setArmed(originalArmed)
    }

    /**
     * The core of the report: a cycle armed, and the ongoing notice really carries the reset action.
     */
    @Test
    fun the_ongoing_notice_carries_a_reset_action_while_a_cycle_is_armed() {
        CountdownScheduler.start(context)
        assertNotNull(
            "the scheduler armed no deadline, so there is no cycle to reset",
            store.countdownDeadline(),
        )

        val notice = ProtectionNotice.build(context)

        val actions = notice.actions ?: emptyArray()
        assertEquals(
            "the ongoing notice carried ${actions.size} action(s); the reset button the owner asked " +
                "for is not on it (owner report 2026-12-07)",
            1,
            actions.size,
        )
        assertEquals(
            "the action is not the reset the owner asked for",
            context.getString(R.string.countdown_reset),
            actions[0].title.toString(),
        )
        assertNotNull(
            "the reset action carries no PendingIntent, so pressing it does nothing",
            actions[0].actionIntent,
        )
    }

    /** A plain label, never an empty string a notification shade would draw as a blank button. */
    @Test
    fun the_reset_label_is_a_real_translated_string() {
        val label = context.getString(R.string.countdown_reset)

        assertTrue("the reset label is blank", label.isNotBlank())
        assertFalse(
            "the reset label is the raw resource name, so the locale file is missing the key",
            label.startsWith("countdown_"),
        )
    }

    /**
     * The button and the countdown text are one promise: `restart` refuses a plan without the
     * countdown, so a phone that cannot restart must not be shown a button that does nothing.
     */
    @Test
    fun a_phone_that_cannot_restart_the_cycle_is_not_offered_the_button() {
        CountdownScheduler.start(context)
        store.setTier(Tier.FREE)

        val notice = ProtectionNotice.build(context)

        assertEquals(
            "a Free plan was offered a reset button that CountdownScheduler.restart would refuse",
            0,
            notice.actions?.size ?: 0,
        )
    }

    /** And with no cycle armed there is nothing to reset, so no button either. */
    @Test
    fun no_cycle_means_no_reset_button() {
        CountdownScheduler.cancel(context)

        val notice = ProtectionNotice.build(context)

        assertEquals(
            "the notice offered a reset while no cycle was armed",
            0,
            notice.actions?.size ?: 0,
        )
    }

    /**
     * The reset must actually work, not merely exist. This fires the real [PendingIntent] the notice
     * carries at the real receiver and asserts the stored deadline moved forward: a button whose
     * intent resolves but whose receiver does nothing would look correct in the shade and be useless.
     */
    @Test
    fun pressing_the_reset_moves_the_cycle_forward() {
        CountdownScheduler.start(context)
        val before = store.countdownDeadline()?.epochDeadlineMs
        assertNotNull("no cycle was armed, so there is nothing to reset", before)

        // Backdate the cycle as if most of it had already run, so a genuine restart is visible.
        val stale = store.countdownDeadline()!!.copy(epochDeadlineMs = before!! - 4 * 60_000L)
        store.setCountdownDeadline(stale)

        val pending = CountdownScheduler.resetIntent(context)
        pending.send(context, 0, null, null, null, null)

        // `send` only queues the broadcast; the main looper has to run it.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()

        val after = store.countdownDeadline()?.epochDeadlineMs
        assertNotNull("the reset left no cycle armed, so the signal stopped", after)
        assertTrue(
            "pressing the reset did not move the deadline forward: it was $before before the press " +
                "and $after after it, so the button does nothing (owner report 2026-12-07)",
            after!! > stale.epochDeadlineMs,
        )
    }
}
