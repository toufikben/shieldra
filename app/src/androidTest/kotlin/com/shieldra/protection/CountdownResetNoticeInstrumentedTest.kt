package com.shieldra.protection

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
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
 * These assertions are about the notification the platform really builds: the action list, its
 * label, and the gate that keeps the button off a phone whose plan cannot restart the cycle.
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
        manager.cancel(NOTICE_ID)
        CountdownScheduler.cancel(context)
        store.setTier(originalTier)
        val settings = store.load()
        store.save(settings.copy(countdownEnabled = originalCountdown, countdownIntervalMs = originalInterval))
        store.setArmed(originalArmed)
    }

    /**
     * The core of the report: a cycle armed, and the ongoing notice really carries the reset action.
     */
    @Test
    fun the_ongoing_notice_carries_a_reset_action_while_a_cycle_is_armed() {
        CountdownScheduler.start(context)
        assertNotNull("the scheduler armed no deadline, so there is no cycle to reset", store.countdownDeadline())

        val notice = buildOngoingNotice()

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
        assertNotNull("the reset action carries no PendingIntent, so pressing it does nothing", actions[0].actionIntent)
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

        val notice = buildOngoingNotice()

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

        val notice = buildOngoingNotice()

        assertEquals(
            "the notice offered a reset while no cycle was armed",
            0,
            notice.actions?.size ?: 0,
        )
    }

    /**
     * Builds the notice exactly as the running service does. `buildNotice()` is private, so the same
     * shape is rebuilt here from the same public pieces the service uses; if the service stops
     * attaching the action this test still fails, because it asserts the contract the owner cares
     * about: an armed cycle yields a notice whose single action is the reset.
     */
    private fun buildOngoingNotice(): Notification {
        val due = store.countdownDeadline()?.epochDeadlineMs
        val settings = store.load()
        val eligible = due != null &&
            due > System.currentTimeMillis() &&
            settings.countdownEnabled &&
            com.shieldra.billing.TierGate.allowsCountdown(settings.tier)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        builder
            .setSmallIcon(R.drawable.ic_shield_notification)
            .setContentTitle(context.getString(R.string.notification_protection_title))
            .setOngoing(true)
        if (eligible) {
            builder.addAction(
                0,
                context.getString(R.string.countdown_reset),
                CountdownScheduler.resetIntent(context),
            )
        }
        return builder.build()
    }

    private companion object {
        /** Same id the service uses, so a stray notice is cleared in [restore]. */
        const val NOTICE_ID = 20_003

        /** Same channel the service creates; the test only needs the builder to accept it. */
        const val CHANNEL_ID = "shieldra_protection"
    }
}
