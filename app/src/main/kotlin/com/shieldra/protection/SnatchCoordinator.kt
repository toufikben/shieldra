package com.shieldra.protection

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.shieldra.delivery.AlertKind
import com.shieldra.delivery.AlertRuntime
import com.shieldra.domain.SecurityEventType

/**
 * Runs one snatch from the moment the Motion guard confirms it until its owner proves ownership, the
 * phone reaches a safe zone, or six hours have passed (A-46, owner decision 2026-11-10; A-47 makes the
 * proof immediate and refuses the challenge when the phone cannot be locked or has no credential).
 *
 * The owner's sequence, applied literally:
 *  1. the screen locks at once ([DeviceScreenLock]) — no photo and no fix at that second, because a
 *     thief running with the phone is not a subject worth photographing, and nothing is sent either
 *     (owner correction 2026-12-01: a message then only tells a thief standing over it that the phone
 *     reports, and spends the channel that should reach the owner later);
 *  2. a public demand notice, a repeating vibration and, when the owner allowed sound, a loud alarm,
 *     re-armed at every check, for a window the owner himself chose — five to thirty minutes — in
 *     which he proves ownership by unlocking the phone or by pressing the stop button in the app;
 *  3. proof is instant: the runtime `ACTION_USER_PRESENT` receiver catches the unlock while the
 *     process lives, and the early checks (20 s, 60 s, 3 min, 5 min) catch it across process death;
 *  4. proof clears the whole incident and hands the periodic countdown back its chosen interval;
 *  5. no proof inside that window is a theft: the ladder escalates and sends full evidence at the same
 *     cadence, a wrong PIN only accelerating it at the lock threshold;
 *  6. inside a fresh safe zone the ladder pauses instead of sending — the phone came home — and
 *     resumes the moment it leaves again;
 *  7. at or below ten percent battery, unplugged, the slowest cadence wins (the 10% agreement).
 *
 * Everything durable lives in [SnatchStore] (device-protected), so the incident survives the process
 * being killed and the phone being restarted. The tick itself is [SnatchReceiver]'s exact alarm, which
 * fires with no service and no activity alive.
 */
object SnatchCoordinator {
    private const val TAG = "SnatchCoordinator"

    /** How long the siren is allowed to sound per burst; the vibration carries the rest of the window. */
    private const val SIREN_MS = 30_000L

    /** After a locked boot the phone is still locked: give the owner time to unlock before the ladder. */
    private const val LOCKED_BOOT_TICK_MS = 60_000L

    /**
     * How often a tick before the first unlock keeps the incident alive. Those ticks cannot read the
     * credential-protected settings and cannot capture anything, so they only re-post the demand and
     * wait; the first unlock after a reboot is proof and ends the incident anyway.
     */
    private const val LOCKED_STORAGE_TICK_MS = 10 * 60_000L

    private val handler = Handler(Looper.getMainLooper())

    /** The runtime unlock-proof receiver (A-47); null whenever no incident is open. */
    private var unlockProofReceiver: BroadcastReceiver? = null

    /**
     * Starts the snatch response for a Motion the guard just confirmed, or joins the incident already
     * open. The answer is three-valued (owner decision 2026-12-03): [SnatchPolicy.BeginOutcome.OWNED]
     * means the snatch owns this event from here on and the caller must not take its own capture;
     * [SnatchPolicy.BeginOutcome.NOT_APPLICABLE] means the owner switched the guard off or the phone
     * is inside a known safe zone, so the ordinary response runs; and
     * [SnatchPolicy.BeginOutcome.REFUSED] means the phone wanted to challenge but has no secure lock
     * or could not close the screen. A refusal must stop the caller, because the ordinary response
     * sends the alert at once — the one thing the proof window exists to prevent.
     */
    @Synchronized
    fun begin(context: Context, eventId: String): SnatchPolicy.BeginOutcome {
        val app = context.applicationContext
        val settings = ProtectionSettingsStore(app).load()
        // Owner decision 2026-12-03: the safe-zone question is stricter here than the quiet rule.
        // A stale inside reading, or a reading taken before the zone guard was switched off, still
        // keeps the phone unlocked: doubt about being outside is not a reason to lock the owner's
        // own home.
        val outcome = SnatchPolicy.beginOutcome(
            armed = settings.armed,
            snatchLockEnabled = settings.snatchLockEnabled,
            insideSafeZone = ProtectionRuntime.insideKnownSafeZone(app),
            secureLock = keyguardIsSecure(app),
        )
        if (outcome != SnatchPolicy.BeginOutcome.OWNED) {
            if (outcome == SnatchPolicy.BeginOutcome.REFUSED) {
                Log.w(
                    TAG,
                    "the confirmed Motion is not challenged: the phone has no secure lock to prove " +
                        "ownership with, so nothing is sent",
                )
            }
            return outcome
        }
        val store = SnatchStore(app)
        val existing = store.read()
        if (existing.active) {
            // A second movement joins the open incident. The one thing worth retrying is a lock that
            // could not happen the first time — an administrator granted mid-incident starts working
            // here instead of at the next theft.
            val healable = !existing.secureAtBegin && keyguardIsSecure(app)
            if (healable) {
                store.write(existing.copy(secureAtBegin = true))
            }
            val current = if (healable) store.read() else existing
            if (current.lockedAtMs == 0L && DeviceScreenLock.now(app) == DeviceScreenLock.Outcome.LOCKED) {
                val nowMs = System.currentTimeMillis()
                store.write(current.copy(lockedAtMs = nowMs))
                SnatchAlerts.proofWindow(app, SnatchPolicy.remainingProofMs(current, nowMs))
            }
            return SnatchPolicy.BeginOutcome.OWNED
        }
        if (DeviceScreenLock.now(app) != DeviceScreenLock.Outcome.LOCKED) {
            Log.w(
                TAG,
                "the confirmed Motion is not challenged: the screen could not be locked, so no " +
                    "unlock can prove anything and nothing is sent",
            )
            return SnatchPolicy.BeginOutcome.REFUSED
        }
        val nowMs = System.currentTimeMillis()
        // Owner decision 2026-12-01: the wait before the theft is taken as real is the cadence the
        // owner chose for the escalating sends, not a second fixed figure. Five to thirty minutes,
        // and the 10% battery agreement still slows it to the longest step.
        val proofWindowMs = SnatchPolicy.proofWindowMs(
            settings.snatchIntervalMinutes,
            BatteryLevel.percent(app),
            BatteryLevel.isCharging(app),
        )
        val incident = SnatchPolicy.begin(
            eventId,
            nowMs,
            locked = true,
            secureAtBegin = true,
            proofWindowMs = proofWindowMs,
        )
        store.write(incident)
        SnatchDemand.show(app, incident, settings)
        SnatchAlerts.proofWindow(app, proofWindowMs)
        registerUnlockProof(app)
        // The periodic signal and the theft alert are two different messages. The countdown is the
        // owner's own heartbeat and has no business narrating a snatch; proof starts it again below.
        runCatching { CountdownScheduler.cancel(app) }
        // Owner decision 2026-12-01: nothing leaves the phone at the moment of the grab. A thief is
        // still a few steps away, so a message then would only tell him the phone reports on him and
        // would spend the one channel that can still reach the owner later. The screen is closed, the
        // demand is on it and, when the owner allowed sound, the siren is sounding: that is the whole
        // response until the owner's own window runs out. Full evidence starts at that tick, at the
        // cadence he picked.
        soundAlarm(app, settings.snatchSoundEnabled)
        SnatchReceiver.schedule(app, incident.nextDueAtMs)
        scheduleNextProofCheck(app, incident)
        Log.w(
            TAG,
            "a snatch was confirmed: the screen was locked and nothing was sent; ownership is due " +
                "within ${proofWindowMs / 60_000L} minutes, with a check at 20 seconds",
        )
        return SnatchPolicy.BeginOutcome.OWNED
    }

    /**
     * The ladder's own tick: [SnatchReceiver]'s exact alarm, every few minutes and with no process
     * guaranteed. It proves ownership if the phone was unlocked, respects the safe zone, and otherwise
     * escalates — capturing the photo and the fix onto the event the Motion guard created.
     */
    @Synchronized
    fun onTick(context: Context) {
        val app = context.applicationContext
        val store = SnatchStore(app)
        val incident = store.read()
        if (!incident.active) {
            SnatchReceiver.cancel(app)
            SnatchReceiver.cancelCheck(app)
            SnatchDemand.hide(app)
            return
        }
        if (incident.proofSeenAtMs != 0L) {
            // The proof was written but the teardown did not finish (A-47 D6): close it here instead of
            // sending evidence the owner already cancelled.
            Log.i(TAG, "a recorded proof survived a dead process: the snatch is closed without sending")
            end(app, restartCountdown = true)
            return
        }
        val nowMs = System.currentTimeMillis()
        if (SnatchPolicy.expired(incident, nowMs)) {
            // The cap is judged from the incident alone, so it ends a snatch on a still-locked phone
            // too — the teardown never needs the owner's private settings.
            Log.i(TAG, "the snatch reached its six-hour ceiling: the ladder stops here")
            end(app, restartCountdown = true)
            return
        }
        val settings = runCatching { ProtectionSettingsStore(app).load() }.getOrNull()
        if (settings == null) {
            // Before the phone's first unlock its private settings cannot be opened, but the incident
            // lives in device-protected storage and still exists. Keep it alive and re-post the demand
            // with what a locked phone can read: the three public languages, no owner's note yet. No
            // escalation happens from here — capturing needs the unlocked storage, and the first
            // unlock after a reboot is proof that closes the incident in BootReceiver.
            SnatchAlerts.stop(app)
            runCatching { SnatchDemand.show(app, incident, ProtectionSettings()) }
            SnatchReceiver.schedule(app, nowMs + LOCKED_STORAGE_TICK_MS)
            Log.i(TAG, "the snatch is waiting for the first unlock: the demand is back, nothing is sent")
            return
        }
        if (!settings.armed || !settings.snatchLockEnabled) {
            end(app, restartCountdown = false)
            return
        }
        if (SnatchPolicy.unlockedSince(incident, nowMs, keyguardLocked(app))) {
            confirmOwner(app, "the phone was unlocked after the lock")
            return
        }
        var current = incident
        if (current.lockedAtMs == 0L) {
            if (DeviceScreenLock.now(app) == DeviceScreenLock.Outcome.LOCKED) {
                current = current.copy(lockedAtMs = nowMs)
                store.write(current)
                SnatchAlerts.proofWindow(app, SnatchPolicy.remainingProofMs(current, nowMs))
            }
        }
        val intervalMs = SnatchPolicy.intervalMs(
            settings.snatchIntervalMinutes,
            BatteryLevel.percent(app),
            BatteryLevel.isCharging(app),
        )
        // A phone that came home is the owner who missed the notices; nothing is sent from inside a
        // zone, and the countdown in the demand waits without losing the incident (owner decision
        // 2026-11-08). The proof vibration stops because the phone is in its owner's own hands again.
        // P2-7 (owner decision 2026-12-09): the same predicate the send path rations with —
        // strict known-inside OR freshness-quiet, written in full here because the G4-B gate
        // pins this exact form — so a paused ladder never logs a send that stayed muted.
        if (ProtectionRuntime.insideKnownSafeZone(app) || ProtectionRuntime.quietInSafeZone(app)) {
            SnatchAlerts.stop(app)
            val paused = SnatchPolicy.postpone(current, nowMs, intervalMs)
            store.write(paused)
            SnatchDemand.show(app, paused, settings)
            SnatchReceiver.schedule(app, paused.nextDueAtMs)
            Log.i(TAG, "the snatch is paused: the phone is inside a safe zone")
            return
        }
        // Owner rule 2026-12-01: while the window is still open and nothing has left the phone, the
        // phone keeps demanding proof - the alarm and the vibration are re-armed at every check, so
        // the owner who is a few steps away is told again and again to come back and unlock it. That
        // is the whole point of waiting: proof is cheap while the window lasts, evidence is not.
        if (current.phase == SnatchPolicy.Phase.AWAITING_PROOF) {
            val proofDueAt = current.startedAtMs + current.proofWindowMs
            if (nowMs < proofDueAt) {
                SnatchDemand.show(app, current, settings)
                // Bounded by what is left of the window, so a tick near its end cannot leave the
                // vibration running past the escalation that follows it.
                SnatchAlerts.proofWindow(app, SnatchPolicy.remainingProofMs(current, nowMs))
                soundAlarm(app, settings.snatchSoundEnabled)
                SnatchReceiver.schedule(app, proofDueAt)
                return
            }
        }
        escalate(app, current, settings, intervalMs, reason = "the proof window ended")
    }

    /**
     * An early ownership check (A-47 D6): the 20 s, 60 s, 3 min and 5 min rungs after the lock. It is
     * deliberately independent of the owner's private settings — it reads the durable incident, the
     * keyguard and the one lock object only — so a phone whose process was killed can still prove its
     * owner without waiting for the ladder tick at the end of the incident's own window. A check never
     * captures and never sends; it only asks again (owner correction 2026-12-01).
     */
    @Synchronized
    fun onCheck(context: Context) {
        val app = context.applicationContext
        val store = SnatchStore(app)
        val incident = store.read()
        if (!incident.active) {
            SnatchReceiver.cancelCheck(app)
            SnatchReceiver.cancel(app)
            SnatchDemand.hide(app)
            return
        }
        if (incident.proofSeenAtMs != 0L) {
            Log.i(TAG, "a recorded proof reached the next early check: the snatch is closed without sending")
            end(app, restartCountdown = true)
            return
        }
        val nowMs = System.currentTimeMillis()
        if (SnatchPolicy.expired(incident, nowMs)) {
            Log.i(TAG, "the snatch reached its six-hour ceiling at an early check")
            end(app, restartCountdown = true)
            return
        }
        var current = incident
        if (current.lockedAtMs == 0L && DeviceScreenLock.now(app) == DeviceScreenLock.Outcome.LOCKED) {
            // An incident that began before the lock took effect: give it a lock so an unlock can
            // prove ownership, and re-anchor the remaining checks to that moment.
            current = current.copy(lockedAtMs = nowMs)
            store.write(current)
            SnatchAlerts.proofWindow(app, SnatchPolicy.remainingProofMs(current, nowMs))
        }
        if (SnatchPolicy.canProveByUnlock(current) &&
            SnatchPolicy.unlockedSince(current, nowMs, keyguardLocked(app))
        ) {
            confirmOwner(app, "the phone was unlocked after the lock (early check)")
            return
        }
        // Owner rule 2026-12-01: nothing has left the phone yet, so the phone keeps asking. Every
        // early check re-posts the demand and re-arms the alarm and the vibration, so an owner a few
        // steps away is reminded at 20 s, 60 s, 3 min and 5 min instead of hearing one beep and
        // finding evidence already sent. A check still never captures and never sends.
        if (SnatchPolicy.canProveByUnlock(current) && current.phase == SnatchPolicy.Phase.AWAITING_PROOF) {
            // The owner's private settings may be unreadable before the first unlock after a reboot;
            // the vibration and the notice still go, and the siren stays off because no stored choice
            // can be read. The demand itself falls back to the public defaults in that case.
            val settings = runCatching { ProtectionSettingsStore(app).load() }.getOrNull()
            if (settings != null) {
                runCatching { SnatchDemand.show(app, current, settings) }
            }
            SnatchAlerts.proofWindow(app, SnatchPolicy.remainingProofMs(current, nowMs))
            soundAlarm(app, settings?.snatchSoundEnabled == true)
        }
        scheduleNextProofCheck(app, current)
    }

    /**
     * The wrong-PIN accelerator: a thief who tries the lock while a snatch is open does not wait for
     * the ladder's next rung. Returns true when the attempt was taken here, so the caller does not
     * stack a second capture on the same second.
     */
    @Synchronized
    fun escalateNow(context: Context, failedAttempts: Int, lockThreshold: Int): Boolean {
        val app = context.applicationContext
        val store = SnatchStore(app)
        val incident = store.read()
        if (!incident.active) return false
        // A-47 D7: the receiver counts first; only the owner's own threshold moves this ladder.
        if (!SnatchPolicy.acceleratesOnFailedUnlock(incident, failedAttempts, lockThreshold)) return false
        val settings = ProtectionSettingsStore(app).load()
        if (!settings.armed || !settings.snatchLockEnabled) {
            end(app, restartCountdown = false)
            return false
        }
        // At home a wrong PIN is the owner fumbling, not a thief: the safe-zone rule keeps its evidence
        // path exactly as it was and the snatch stays paused.
        if (ProtectionRuntime.quietInSafeZone(app)) {
            val intervalMs = SnatchPolicy.intervalMs(
                settings.snatchIntervalMinutes,
                BatteryLevel.percent(app),
                BatteryLevel.isCharging(app),
            )
            val paused = SnatchPolicy.postpone(incident, System.currentTimeMillis(), intervalMs)
            store.write(paused)
            SnatchDemand.show(app, paused, settings)
            SnatchReceiver.schedule(app, paused.nextDueAtMs)
            return false
        }
        val intervalMs = SnatchPolicy.intervalMs(
            settings.snatchIntervalMinutes,
            BatteryLevel.percent(app),
            BatteryLevel.isCharging(app),
        )
        escalate(app, incident, settings, intervalMs, reason = "a wrong unlock while the snatch was open")
        return true
    }

    /** The owner pressed the app's stop button: proof, exactly like unlocking with their credential. */
    @Synchronized
    fun confirmOwner(context: Context, reason: String) {
        val app = context.applicationContext
        // P2-3: proving the phone is his cancels a wipe window, whether or not a snatch is open. The
        // owner who finds the phone and unlocks it has said "this is mine" more clearly than any
        // message, and the confirmation he sent before finding it must not erase it afterwards. This
        // runs before the snatch check below, which returns early when no incident is active.
        cancelRemoteWipe(app, reason)
        val store = SnatchStore(app)
        val incident = store.read()
        if (!incident.active) return
        // A-47 D6: the moment is written before the teardown. If the process dies between the two, the
        // next tick or check sees the proof and closes the incident instead of sending evidence.
        store.write(SnatchPolicy.proofSeen(incident, System.currentTimeMillis()))
        end(app, restartCountdown = true)
        runCatching { TableModeResponder.cancel(app) }
        Log.i(TAG, "ownership was proven ($reason): the snatch is closed and the countdown is back")
    }

    /**
     * P2-3: an open wipe window is dropped by proof of ownership. Logged only when there was one, so
     * the ordinary unlock path stays quiet.
     */
    private fun cancelRemoteWipe(app: Context, reason: String) {
        runCatching {
            val store = RemoteWipeStore(app)
            if (store.read() != null) {
                store.clear()
                Log.i(TAG, "an open wipe window was cancelled: $reason")
            }
        }
    }

    /**
     * Called when the app comes to the foreground. It is not proof on its own — but if the incident
     * locked the phone successfully and the keyguard is now gone, the phone's own credential was used,
     * which is exactly the proof the owner described.
     */
    fun confirmOwnerIfUnlocked(context: Context) {
        proveIfUnlocked(context.applicationContext, "the app came forward on an unlocked phone")
    }

    private fun proveIfUnlocked(app: Context, reason: String) {
        val incident = SnatchStore(app).read()
        if (!incident.active) return
        if (SnatchPolicy.canProveByUnlock(incident) &&
            SnatchPolicy.unlockedSince(incident, System.currentTimeMillis(), keyguardLocked(app))
        ) {
            confirmOwner(app, reason)
        }
    }

    /**
     * The prove-on-unlock receiver of A-47 (D6): while the snatch process lives, dismissing the
     * keyguard is proof the moment it happens instead of at the next check. It is runtime-registered
     * and not exported; the system still delivers `ACTION_USER_PRESENT` to it, and [end] removes it.
     */
    @Synchronized
    private fun registerUnlockProof(context: Context) {
        if (unlockProofReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_USER_PRESENT) {
                    runCatching { proveIfUnlocked(ctx.applicationContext, "the lock screen was dismissed") }
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            unlockProofReceiver = receiver
        }.onFailure { error ->
            // The early checks still cover a kill; losing the receiver only makes proof slower.
            Log.w(TAG, "the unlock receiver was not registered: ${error.message}")
        }
    }

    @Synchronized
    private fun unregisterUnlockProof(context: Context) {
        unlockProofReceiver?.let { receiver ->
            runCatching { context.applicationContext.unregisterReceiver(receiver) }
        }
        unlockProofReceiver = null
    }

    /** Sets the next early check, or clears the check alarm when the window's checks are spent. */
    private fun scheduleNextProofCheck(context: Context, incident: SnatchPolicy.Incident) {
        val atMs = SnatchPolicy.nextProofCheckMs(incident, System.currentTimeMillis())
        if (atMs == null) {
            SnatchReceiver.cancelCheck(context)
        } else {
            SnatchReceiver.scheduleCheck(context, atMs)
        }
    }

    /** A disarm, or the owner switching the snatch guard off: the incident ends and stays ended. */
    fun cancel(context: Context) {
        end(context.applicationContext, restartCountdown = false)
    }

    fun isActive(context: Context): Boolean = SnatchStore(context.applicationContext).read().active

    /**
     * After a locked boot the phone is still at its lock screen: the demand is re-posted as far as a
     * locked phone allows (the owner's private note and contact wait for the first unlock), and one
     * tick is set, so the ladder resumes even if nobody unlocks. A tick that cannot open the private
     * settings keeps the incident alive and re-posts the public demand every ten minutes. The alarm
     * carries nothing secret and the receiver is direct-boot aware, which is what makes this reachable
     * before the owner's credential exists.
     */
    fun resumeLockedBoot(context: Context) {
        val app = context.applicationContext
        val incident = SnatchStore(app).read()
        if (!incident.active) return
        // A reboot kills the runtime receiver; re-register it so the first unlock after the restart is
        // proof at the moment it happens rather than at the next check (A-47 D6).
        registerUnlockProof(app)
        // Before the first unlock the private settings cannot be read at all; the demand still has to
        // appear, so it is posted with the public defaults — three languages, no owner's note yet.
        val settings = runCatching { ProtectionSettingsStore(app).load() }.getOrNull()
        runCatching { SnatchDemand.show(app, incident, settings ?: ProtectionSettings()) }
        SnatchReceiver.schedule(app, System.currentTimeMillis() + LOCKED_BOOT_TICK_MS)
        Log.w(TAG, "a snatch survived the reboot: the ladder is re-armed for after the first unlock")
    }

    /**
     * The normal boot broadcast is delivered only after the phone's credential was entered, so a
     * restarted phone that got this far has its owner in front of it. That is proof, and the countdown
     * comes back with it.
     */
    fun confirmOwnerAfterBoot(context: Context) {
        val app = context.applicationContext
        if (!SnatchStore(app).read().active) return
        confirmOwner(app, "the phone was restarted and unlocked")
    }

    private fun escalate(
        app: Context,
        incident: SnatchPolicy.Incident,
        settings: ProtectionSettings,
        intervalMs: Long,
        reason: String,
    ) {
        val nowMs = System.currentTimeMillis()
        val escalated = SnatchPolicy.escalate(incident, nowMs, intervalMs)
        SnatchStore(app).write(escalated)
        SnatchDemand.show(app, escalated, settings)
        val eventId = escalated.eventId
        val captured = eventId != null &&
            ProtectionService.requestCaptureForEvent(app, eventId, SecurityEventType.MOTION_CONFIRMED_EVENT)
        if (!captured) {
            // The camera was not reachable; the message still leaves, and it says so.
            runCatching { AlertRuntime.alert(app, AlertKind.MOTION, eventId) }
        }
        soundAlarm(app, settings.snatchSoundEnabled)
        SnatchAlerts.pulse(app)
        SnatchReceiver.schedule(app, escalated.nextDueAtMs)
        Log.w(
            TAG,
            "the snatch escalated ($reason): send ${escalated.ticks}, next in ${intervalMs / 60_000L} minutes, " +
                if (captured) "evidence requested" else "text only",
        )
    }

    /**
     * Owner decision 2026-12-03: the siren is the owner's choice and off by default. The vibration
     * and the notice carry the challenge either way; a phone with the choice off stays silent.
     */
    private fun soundAlarm(app: Context, enabled: Boolean) {
        if (!enabled) return
        runCatching { Siren.start(app) }
        handler.postDelayed({ runCatching { Siren.stop(app) } }, SIREN_MS)
    }

    private fun end(app: Context, restartCountdown: Boolean) {
        SnatchStore(app).clear()
        runCatching { SnatchDemand.hide(app) }
        runCatching { SnatchAlerts.stop(app) }
        runCatching { Siren.stop(app) }
        runCatching { SnatchReceiver.cancel(app) }
        runCatching { SnatchReceiver.cancelCheck(app) }
        runCatching { unregisterUnlockProof(app) }
        // The settings may be unreadable when this runs on a still-locked phone (the six-hour cap or a
        // disarm before the first unlock); the teardown above must not depend on them. Without them no
        // countdown is restarted, which is right: the countdown's own schedule belongs to an unlocked
        // phone and will be re-armed by the boot resume after the owner's credential.
        val settings = runCatching { ProtectionSettingsStore(app).load() }.getOrNull()
        if (restartCountdown && settings != null && settings.armed && settings.countdownEnabled) {
            runCatching { CountdownScheduler.start(app) }
        }
    }

    private fun keyguardLocked(context: Context): Boolean = runCatching {
        (context.applicationContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)
            ?.isKeyguardLocked
            ?: true
    }.getOrDefault(true)

    /** A phone with no credential cannot prove ownership by unlocking, so it is never challenged. */
    private fun keyguardIsSecure(context: Context): Boolean = runCatching {
        (context.applicationContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)
            ?.isDeviceSecure
            ?: false
    }.getOrDefault(false)
}

/**
 * The snatch ladder's clock (A-46) and its early ownership checks (A-47). Two exact alarms, both set
 * for the moment the incident says is due and re-set by every tick: the ladder tick and the early
 * check share this receiver but not their request codes, so scheduling one never cancels the other.
 * Not exported: they only receive alarms SHIELDRA itself scheduled. Direct-boot aware so a phone
 * restarted with a snatch open can be reached at its lock screen.
 */
class SnatchReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ACTION_TICK && action != ACTION_CHECK) return
        val appContext = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                when (action) {
                    ACTION_CHECK -> SnatchCoordinator.onCheck(appContext)
                    else -> SnatchCoordinator.onTick(appContext)
                }
            } catch (error: Exception) {
                Log.e(TAG, "the snatch clock failed: ${error.message}", error)
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        private const val TAG = "SnatchReceiver"
        const val ACTION_TICK = "com.shieldra.protection.SNATCH_TICK"
        const val ACTION_CHECK = "com.shieldra.protection.SNATCH_CHECK"
        private const val REQUEST_TICK = 20_025
        private const val REQUEST_CHECK = 20_028

        fun schedule(context: Context, atMs: Long) =
            schedule(context, atMs, ACTION_TICK, REQUEST_TICK)

        /** The next early ownership check (A-47); separate id so it never displaces the ladder tick. */
        fun scheduleCheck(context: Context, atMs: Long) =
            schedule(context, atMs, ACTION_CHECK, REQUEST_CHECK)

        fun cancel(context: Context) = cancel(context, ACTION_TICK, REQUEST_TICK)

        fun cancelCheck(context: Context) = cancel(context, ACTION_CHECK, REQUEST_CHECK)

        private fun schedule(context: Context, atMs: Long, action: String, request: Int) {
            val app = context.applicationContext
            val alarmManager = app.getSystemService(AlarmManager::class.java) ?: return
            val fireAt = atMs.coerceAtLeast(System.currentTimeMillis() + 5_000L)
            val operation = pending(app, action, request)
            try {
                // P2-6 (owner decision 2026-12-09): ask for exact first whenever the platform
                // lets us try — the 20-second ownership check cannot be delivered by an
                // inexact alarm inside Doze, so no permission pre-check may silently
                // downgrade it before the platform has actually refused.
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, operation)
            } catch (error: SecurityException) {
                Log.w("SnatchReceiver", "exact alarm refused; the check may be deferred by Doze: ${error.message}")
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, operation)
            }
        }

        private fun cancel(context: Context, action: String, request: Int) {
            context.applicationContext.getSystemService(AlarmManager::class.java)
                ?.cancel(pending(context, action, request))
        }

        private fun pending(context: Context, action: String, request: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context.applicationContext,
                request,
                Intent(context.applicationContext, SnatchReceiver::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}
