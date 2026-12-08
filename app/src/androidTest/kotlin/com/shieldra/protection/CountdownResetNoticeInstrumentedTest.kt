package com.shieldra.protection

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
        // P1-2: arming the periodic signal now requires the armed flag. The emulator under CI has
        // protection disarmed by default, and `save()` never writes `armed` (A-44), so without this
        // the scheduler would refuse every cycle — which is what these tests exercise.
        store.setArmed(true)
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
        val reset = actions.firstOrNull {
            it.title.toString() == context.getString(R.string.countdown_reset)
        }
        assertNotNull(
            "the ongoing notice carried ${actions.size} action(s) and none of them is the reset the " +
                "owner asked for (owner report 2026-12-07)",
            reset,
        )
        assertNotNull(
            "the reset action carries no PendingIntent, so pressing it does nothing",
            reset!!.actionIntent,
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
     *
     * Counted by label rather than by total, because the notice always carries the silent-panic
     * action (owner decision 2026-12-07) — panic is not conditional on a plan or a cycle.
     */
    @Test
    fun a_phone_that_cannot_restart_the_cycle_is_not_offered_the_button() {
        CountdownScheduler.start(context)
        store.setTier(Tier.FREE)

        val notice = ProtectionNotice.build(context)

        assertEquals(
            "a Free plan was offered a reset button that CountdownScheduler.restart would refuse",
            0,
            resetActions(notice),
        )
    }

    /** And with no cycle armed there is nothing to reset, so no reset button either. */
    @Test
    fun no_cycle_means_no_reset_button() {
        CountdownScheduler.cancel(context)

        val notice = ProtectionNotice.build(context)

        assertEquals(
            "the notice offered a reset while no cycle was armed",
            0,
            resetActions(notice),
        )
    }

    /** The count of actions whose label is the reset, whichever other actions the notice carries. */
    private fun resetActions(notice: android.app.Notification): Int {
        val reset = context.getString(R.string.countdown_reset)
        return notice.actions.orEmpty().count { it.title.toString() == reset }
    }

    /**
     * Owner decision 2026-12-07: the silent panic press must be reachable from the shade without
     * unlocking the phone, in every state — including a phone where nothing is armed and the plan
     * cannot run the countdown. It is the one press that must never be gated.
     */
    @Test
    fun the_ongoing_notice_always_carries_the_silent_panic() {
        // Deliberately the least privileged state: no cycle, Free plan.
        CountdownScheduler.cancel(context)
        store.setTier(Tier.FREE)

        val notice = ProtectionNotice.build(context)

        val label = context.getString(R.string.silent_panic)
        val panic = notice.actions.orEmpty().firstOrNull { it.title.toString() == label }
        assertNotNull(
            "the ongoing notice has no silent-panic action, so panic is unreachable without opening " +
                "the app (owner decision 2026-12-07)",
            panic,
        )
        assertNotNull(
            "the silent-panic action carries no PendingIntent, so pressing it does nothing",
            panic!!.actionIntent,
        )
    }

    /** A press must never make a sound: the notice is on a channel that cannot. */
    @Test
    fun the_notice_channel_cannot_make_a_sound() {
        ProtectionNotice.ensureChannel(context)

        val channel = manager.getNotificationChannel(ProtectionNotice.CHANNEL_ID)
        assertNotNull("the ongoing notice channel was never created", channel)
        assertEquals(
            "the ongoing notice channel is no longer IMPORTANCE_MIN, so a heartbeat could ring",
            NotificationManager.IMPORTANCE_MIN,
            channel!!.importance,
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

        // The broadcast does not land synchronously: send() hands the intent to the system, which
        // dispatches it to CountdownReceiver through its own queue. A single waitForIdleSync() can
        // return before the receiver has run, which read the pre-reset deadline and failed here with
        // a correct button (observed on the API 36 emulator, 2026-12-08). Poll the store instead.
        val pollStart = System.currentTimeMillis()
        var after: Long? = null
        while (System.currentTimeMillis() - pollStart < 10_000L) {
            val current = store.countdownDeadline()?.epochDeadlineMs
            if (current != null && current != stale.epochDeadlineMs) {
                after = current
                break
            }
            Thread.sleep(50)
        }

        assertNotNull("the reset left no cycle armed, so the signal stopped", after)
        assertTrue(
            "pressing the reset did not move the deadline forward: it was $before before the press " +
                "and $after after it, so the button does nothing (owner report 2026-12-07)",
            after!! > stale.epochDeadlineMs,
        )
    }

    /**
     * A4 (fix f988d12): the notice used to show "protection active, next signal in ..." on the lock
     * screen, which told a thief when the phone would next report and how much time they had. The
     * whole notice is VISIBILITY_SECRET and the public version says only the app's name.
     *
     * This is asserted here because the builder moved into [ProtectionNotice]; a refactor must not be
     * able to quietly drop the secrecy while the rest of the suite stays green.
     */
    @Test
    fun the_notice_stays_hidden_on_the_lock_screen() {
        CountdownScheduler.start(context)

        val notice = ProtectionNotice.build(context)

        assertEquals(
            "the ongoing notice is no longer VISIBILITY_SECRET, so its title and countdown show on a " +
                "locked screen (A4 regression)",
            Notification.VISIBILITY_SECRET,
            notice.visibility,
        )
        val public = notice.publicVersion
        assertNotNull(
            "the notice has no public version, so a skin that draws a body anyway would show the " +
                "real text on the lock screen (A4 regression)",
            public,
        )
        assertEquals(
            "the lock-screen version still names the protection state instead of only the app",
            context.getString(R.string.app_name),
            public!!.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertFalse(
            "the lock-screen version leaks the next-signal countdown",
            public.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(context.getString(R.string.notification_protection_title)) == true,
        )
    }
}
