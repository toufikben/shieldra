package com.shieldra.protection

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.shieldra.domain.SecurityEventType

/**
 * The owner's periodic signal (A-33): a "dead man's switch" that keeps sending until the owner
 * stops it. Each cycle ends in a capture-and-alert, then the next cycle is armed at once, so it
 * never stops on its own. A snooze notification appears before a cycle fires, letting the owner
 * postpone one cycle; it is posted on a VISIBILITY_SECRET channel and notice (owner decision
 * 2026-12-09), so it is not readable — or actionable — from the lock screen at all.
 *
 * Inside a fresh safe zone the cycle stays quiet (owner decision 2026-11-08): it re-arms as always,
 * so the signal resumes the moment the phone leaves the zone, but it does not capture, send or post
 * the snooze notice while the phone is home — that is the nuisance the owner asked to remove. The
 * deadline is [CountdownDeadline]'s two-clock value, so moving the system clock cannot bring the
 * signal forward or push it back. Exact alarms ([AlarmManager]) wake the CPU for the firing.
 *
 * The countdown is a paid feature, and an alarm already in the clock outlives the plan that armed it
 * (P4-23). So every path that can fire, re-arm or invite the owner to snooze asks the plan at the
 * moment it acts, not only when the cycle was armed.
 */
class CountdownReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val appContext = context.applicationContext
        when (intent?.action) {
            ACTION_EXPIRED -> {
                // P2-1: the snooze notice may still be standing from a cycle the owner ignored. A
                // finished cycle clears it, whatever happens below, so the shade never shows a stale
                // countdown for a cycle that is over.
                appContext.getSystemService(NotificationManager::class.java)
                    ?.cancel(CountdownScheduler.WARNING_NOTIFICATION_ID)
                // P4-23: the alarm in the clock was armed when the plan allowed the countdown, and it
                // does not know the plan changed. A subscription that lapsed mid-cycle would otherwise
                // still send one full capture-and-alert on the free plan, and every later reboot would
                // repeat it from the stored deadline. The switch, the plan and the armed flag are asked
                // here, at the moment the cycle fires, and a cycle that may not run clears what would
                // bring it back.
                val settings = ProtectionSettingsStore(appContext).load()
                if (!settings.armed ||
                    !settings.countdownEnabled ||
                    !com.shieldra.billing.TierGate.allowsCountdown(settings.tier)
                ) {
                    CountdownScheduler.cancel(appContext)
                    return
                }
                // The cycle always continues; only its message inside a safe zone is withheld.
                if (!ProtectionRuntime.quietInSafeZone(appContext)) {
                    ProtectionService.requestCapture(appContext, SecurityEventType.COUNTDOWN_SIGNAL)
                }
                // Continuous: arm the next cycle immediately so it never stops without the owner.
                CountdownScheduler.restart(appContext)
            }
            ACTION_WARNING -> {
                // The notice asks the plan as well as the switch and the armed flag, so it never
                // invites the owner to snooze a cycle that may no longer run (P4-23), nor one on a
                // phone whose protection the owner switched off.
                val armed = ProtectionSettingsStore(appContext).load().armed
                if (armed && !ProtectionRuntime.quietInSafeZone(appContext)) {
                    CountdownScheduler.postSnoozeNotice(appContext)
                }
            }
            ACTION_SNOOZE -> {
                appContext.getSystemService(NotificationManager::class.java)?.cancel(CountdownScheduler.WARNING_NOTIFICATION_ID)
                CountdownScheduler.restart(appContext)
            }
            ACTION_RESET -> {
                // Owner report 2026-12-07: the cycle could only be moved from inside the app, so a
                // phone in someone's pocket went on signalling with no way to push it back without
                // unlocking it. This is the same weakening act the snooze button already performs
                // without an owner check, reached the same way — the ongoing notice is
                // VISIBILITY_SECRET, so the action is only ever tappable with the phone unlocked.
                // Both notices that carry it are dismissed here, because the reset makes them stale.
                appContext.getSystemService(NotificationManager::class.java)
                    ?.cancel(CountdownScheduler.WARNING_NOTIFICATION_ID)
                CountdownScheduler.restart(appContext)
            }
        }
    }

    companion object {
        const val ACTION_EXPIRED = "com.shieldra.protection.COUNTDOWN_EXPIRED"
        const val ACTION_WARNING = "com.shieldra.protection.COUNTDOWN_WARNING"
        const val ACTION_SNOOZE = "com.shieldra.protection.COUNTDOWN_SNOOZE"

        /** Restarts the armed cycle from now, from the ongoing notice's own action button. */
        const val ACTION_RESET = "com.shieldra.protection.COUNTDOWN_RESET"
    }
}

/** Arms, re-arms, cancels and reschedules the countdown cycles. */
object CountdownScheduler {
    const val WARNING_NOTIFICATION_ID = 20_010
    private const val WARNING_REQUEST = 20_011
    private const val EXPIRED_REQUEST = 20_012
    private const val SNOOZE_REQUEST = 20_013
    private const val RESET_REQUEST = 20_014
    private const val WARNING_LEAD_MS = 10 * 60_000L

    /** Floor for the warning lead, so a one-minute cycle still arms a real alarm in the future. */
    private const val MIN_WARNING_LEAD_MS = 10_000L

    /** Starts a fresh cycle from the owner's interval and schedules its alarms. */
    fun start(context: Context) {
        val store = ProtectionSettingsStore(context)
        val settings = store.load()
        // P1-2: arming the periodic signal while protection is disarmed would run a capture on a
        // phone the owner stopped watching. Every caller is already expected to be armed; this is
        // the choke point that keeps a future caller from re-opening the hole.
        if (!settings.armed ||
            !settings.countdownEnabled ||
            !com.shieldra.billing.TierGate.allowsCountdown(settings.tier)
        ) {
            // P4-23: a cycle that may not be armed must also not leave a deadline behind for the boot
            // path to fire. Clearing here keeps the stored value in step with the plan, so a lapsed
            // subscription cannot keep resurrecting a countdown nobody is paying for.
            cancel(context)
            return
        }
        val deadline = CountdownDeadline.start(
            durationMs = settings.countdownIntervalMs,
            nowEpochMs = System.currentTimeMillis(),
            nowElapsedMs = SystemClock.elapsedRealtime(),
        )
        store.setCountdownDeadline(deadline)
        schedule(context, deadline)
        ProtectionService.refreshNotice()
    }

    /** Re-arms the next cycle after one fired or was snoozed; identical to [start] by design. */
    fun restart(context: Context) = start(context)

    /** Re-arms from the stored deadline after a reboot, without resetting the timer. */
    fun rescheduleAfterBoot(context: Context) {
        val store = ProtectionSettingsStore(context)
        val settings = store.load()
        // P1-2: a reboot is not a reason to bring back what the owner switched off. The armed flag is
        // asked first, exactly as for the ordinary fire path, so a phone that was disarmed before the
        // reboot never has a cycle re-armed behind the owner's back.
        if (!settings.armed ||
            !settings.countdownEnabled ||
            !com.shieldra.billing.TierGate.allowsCountdown(settings.tier)
        ) {
            // P4-23: alarms survive nothing, but the stored deadline does, and this path fires it. A
            // phone whose plan lapsed keeps a deadline it may no longer run, so the plan is asked
            // before the stored value is trusted — and a deadline the plan forbids is dropped rather
            // than kept for the next reboot to fire again.
            cancel(context)
            return
        }
        val deadline = store.countdownDeadline()
        if (deadline == null) {
            start(context)
            return
        }
        // Past due after a long power-off: the monotonic clock reset at reboot, so the wall clock
        // decides whether the cycle came due while the phone was off. A phone that comes back inside
        // its own safe zone stays quiet for that cycle, exactly as it would have before the reboot;
        // the next cycle, or the leave-a-zone alert, is what speaks if the phone is not home any more.
        if (deadline.isEpochExpired(System.currentTimeMillis())) {
            if (!ProtectionRuntime.quietInSafeZone(context)) {
                ProtectionService.requestCapture(context, SecurityEventType.COUNTDOWN_SIGNAL)
            }
            start(context)
        } else {
            schedule(context, deadline)
        }
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        alarmManager.cancel(pending(context, CountdownReceiver.ACTION_EXPIRED, EXPIRED_REQUEST))
        alarmManager.cancel(pending(context, CountdownReceiver.ACTION_WARNING, WARNING_REQUEST))
        context.getSystemService(NotificationManager::class.java)?.cancel(WARNING_NOTIFICATION_ID)
        ProtectionSettingsStore(context).setCountdownDeadline(null)
        ProtectionService.refreshNotice()
    }

    /**
     * Owner report 2026-12-07: the reset the ongoing notice carries.
     *
     * The same act [CountdownReceiver] performs for the snooze button, exposed as a
     * [PendingIntent] so `ProtectionService.buildNotice()` can hang it on the one notice that is
     * always up while protection runs. That notice is re-posted every heartbeat, so this action
     * cannot go missing the way the separate ten-minute warning notice did — it was suppressed
     * inside a safe zone and was never scheduled at all for a cycle shorter than its own lead time.
     */
    fun resetIntent(context: Context): PendingIntent = pending(context, CountdownReceiver.ACTION_RESET, RESET_REQUEST)

    private fun schedule(context: Context, deadline: CountdownDeadline) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val now = System.currentTimeMillis()
        setExact(
            alarmManager,
            deadline.epochDeadlineMs.coerceAtLeast(now + 1_000L),
            pending(context, CountdownReceiver.ACTION_EXPIRED, EXPIRED_REQUEST),
        )
        // Owner report 2026-12-07: the warning was pinned to a ten-minute lead, so a cycle the owner
        // set to ten minutes or shorter never got one at all — the alarm was simply never armed, and
        // the reset the notice carries never reached the phone.
        val interval = ProtectionSettingsStore(context).load().countdownIntervalMs
        val warnAt = deadline.epochDeadlineMs - warningLeadMs(interval)
        if (warnAt > now + 5_000L) {
            setExact(alarmManager, warnAt, pending(context, CountdownReceiver.ACTION_WARNING, WARNING_REQUEST))
        }
    }

    /**
     * How long before a cycle fires its warning notice is posted.
     *
     * At most half the cycle, so the notice never appears before the cycle it is about has barely
     * started, and at least [MIN_WARNING_LEAD_MS] so a one-minute cycle still arms an alarm that is
     * genuinely in the future. The old code used the fixed [WARNING_LEAD_MS] alone, which is why a
     * cycle of ten minutes or less never armed a warning at all (owner report 2026-12-07). Pure, so
     * the arithmetic is unit-tested without an alarm manager.
     */
    fun warningLeadMs(intervalMs: Long): Long =
        WARNING_LEAD_MS.coerceAtMost(intervalMs / 2).coerceAtLeast(MIN_WARNING_LEAD_MS)

    private fun setExact(alarmManager: AlarmManager, triggerAtMs: Long, operation: PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
            }
        } catch (error: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, operation)
        }
    }

    fun postSnoozeNotice(context: Context) {
        // P4-23: the notice is an invitation to a paid feature, so it asks the plan as well as the
        // switch — the same question `start` asks before it arms the cycle it is about.
        val settings = ProtectionSettingsStore(context).load()
        if (!settings.countdownEnabled || !com.shieldra.billing.TierGate.allowsCountdown(settings.tier)) return
        // P4-23 / owner decision 2026-12-09 (ب): channels are immutable once created, so the
        // lock-screen visibility of the old "shieldra_countdown" channel could not be repaired in
        // place — a new id is required. The snooze action moves the warning cycle, so the whole
        // notice now lives at the same lock-screen level as the reset action it mirrors.
        val channelId = "shieldra_countdown_v2"
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.deleteNotificationChannel("shieldra_countdown") }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(channelId) == null) {
            manager.createNotificationChannel(
                android.app.NotificationChannel(channelId, context.getString(com.shieldra.app.R.string.countdown_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_SECRET
                },
            )
        }
        val snooze = PendingIntent.getBroadcast(
            context,
            SNOOZE_REQUEST,
            Intent(context, CountdownReceiver::class.java).setAction(CountdownReceiver.ACTION_SNOOZE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notice = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(com.shieldra.app.R.drawable.ic_shield_notification)
            .setContentTitle(context.getString(com.shieldra.app.R.string.countdown_warning_title))
            .setContentText(
                context.getString(
                    com.shieldra.app.R.string.countdown_warning_text,
                    RemainingTimeText.of(
                        context,
                        (ProtectionSettingsStore(context).countdownDeadline()?.epochDeadlineMs ?: System.currentTimeMillis()) -
                            System.currentTimeMillis(),
                    ),
                ),
            )
            .addAction(0, context.getString(com.shieldra.app.R.string.countdown_snooze), snooze)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setAutoCancel(true)
            .build()
        manager.notify(WARNING_NOTIFICATION_ID, notice)
    }

    private fun pending(context: Context, action: String, request: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        request,
        Intent(context, CountdownReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
