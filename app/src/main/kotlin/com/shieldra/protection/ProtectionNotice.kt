package com.shieldra.protection

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.shieldra.app.R

/**
 * The one ongoing notice, built in one place.
 *
 * It lives outside [ProtectionService] because a test cannot start a foreground service cheaply, and
 * a test that rebuilt this notice on its own would keep passing after the service stopped attaching
 * the reset action — it would be asserting on a copy. [ProtectionService] and the instrumented suite
 * therefore call the same function, so the suite really tests what the owner sees.
 */
object ProtectionNotice {

    /** The channel the ongoing notice is posted on; created on first use. */
    const val CHANNEL_ID = "shieldra_protection"

    /** The id the service holds its foreground notice under. */
    const val NOTIFICATION_ID = 20_003

    /**
     * Ensures the channel exists. A channel's lock-screen visibility overrides the one set on the
     * notification, so the secrecy has to be declared here too; an already-created channel keeps the
     * settings it was created with, which is why the notification also carries a public version.
     */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_protection),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
    }

    /**
     * Builds the ongoing notice for the state the settings really hold.
     *
     * The notice says which app is holding the camera and, while a countdown runs, when the next
     * signal leaves the phone. That is a map of the owner's defences, and a thief glancing at a
     * locked screen should not get it (audit report §4, the recon leak), so the whole notice is
     * VISIBILITY_SECRET and the public version can only ever say the app's name.
     *
     * While a cycle is armed it also carries the reset action (owner report 2026-12-07). This is the
     * one notice re-posted every heartbeat, so the button cannot go missing the way the separate
     * ten-minute warning could — that one was never armed for a cycle shorter than its own lead.
     * VISIBILITY_SECRET keeps the notice off the lock screen, so the action is reachable only on an
     * unlocked phone.
     */
    fun build(context: Context): Notification {
        ensureChannel(context)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pending = launch?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val hidden = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.notification_hidden_body))
            .build()
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_notification)
            .setContentTitle(context.getString(R.string.notification_protection_title))
            .setContentText(context.getString(R.string.notification_protection_text))
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setPublicVersion(hidden)
            .apply {
                countdownDeadlineEpochMs(context)?.let { due ->
                    // Plain text re-posted every heartbeat: some skins do not draw a chronometer.
                    setContentText(
                        context.getString(
                            R.string.notification_next_signal,
                            RemainingTimeText.of(context, due - System.currentTimeMillis()),
                        ),
                    )
                    addAction(
                        0,
                        context.getString(R.string.countdown_reset),
                        CountdownScheduler.resetIntent(context),
                    )
                }
            }
            .apply {
                // Owner decision 2026-12-07: the silent panic press, reachable from the shade without
                // unlocking the phone. It is never conditioned on a cycle or a plan: panic is the one
                // press that must work in every state, including on a phone where nothing is armed.
                addAction(
                    0,
                    context.getString(R.string.silent_panic),
                    PendingIntent.getBroadcast(
                        context,
                        PanicReceiver.PANIC_REQUEST,
                        Intent(context, PanicReceiver::class.java).setAction(PanicReceiver.ACTION_PANIC),
                        PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            }
            .apply { pending?.let { setContentIntent(it) } }
            .build()
    }

    /** The stored next-signal time, only while the periodic signal is on and a cycle is running. */
    fun countdownDeadlineEpochMs(context: Context): Long? {
        val store = ProtectionSettingsStore(context)
        val settings = store.load()
        // A-33 + P4-23: the deadline and the reset button are one promise. `restart` refuses a
        // switched-off signal and a plan without the countdown, so showing either on a phone that
        // cannot restart would be a button that does nothing — the same defect the dashboard card was
        // fixed against, checked here with the same two questions.
        if (!settings.countdownEnabled) return null
        if (!com.shieldra.billing.TierGate.allowsCountdown(settings.tier)) return null
        return store.countdownDeadline()?.epochDeadlineMs?.takeIf { it > System.currentTimeMillis() }
    }
}
