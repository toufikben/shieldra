package com.shieldra.protection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.shieldra.delivery.AlertKind
import com.shieldra.delivery.AlertRuntime
import com.shieldra.domain.SecurityEventType

/**
 * Runs the owner's response when the Motion guard confirms the phone was moved (A-33, back to its
 * one-shot shape after the A-45 layer was removed under design B on 2026-11-06; A-46/A-47 then put the
 * snatch lock in front of it, below).
 *
 * The owner picks one of three responses:
 *  - SILENT: capture a photo and a fix and send, quietly.
 *  - SIREN: the same, plus a loud alarm at once.
 *  - GRACE_THEN_SIREN: a few seconds' grace first (set by the owner) in which unlocking the phone
 *    cancels everything — so picking up your own phone does nothing — and only if no one unlocks does
 *    the alarm sound and the alert go out.
 *
 * The capture goes through the live [ProtectionService], so the photo and fix really attach to the
 * Motion incident; if protection is not armed, the guard keeps its own text-only alert. A movement that
 * joins an open incident runs this response again rather than going silent.
 *
 * Owner correction 2026-12-04: every confirmed Motion is a possible snatch, not only the one whose
 * accelerometer shape matched the measured signature. The signature used to decide whether the
 * challenge opened; a confirmed lift that did not match it took the ordinary response, which
 * photographed, fixed and sent at the moment of the grab — the report the owner made. The challenge now
 * opens on the confirmation itself, before the response plan is read, so the screen closes at once and
 * nothing leaves the phone. The signature is still measured and tested as the calibration tool it is,
 * but it no longer gates the response.
 *
 * Inside a fresh safe zone the response keeps only its evidence: the siren stays silent and the message
 * is not sent, while the capture still runs (owner decision 2026-11-08). The strict zone question also
 * holds the message back when the freshness rule would not call the reading quiet, so a stale inside
 * reading cannot send from the owner's own home (owner correction 2026-12-04). A thief who wants a
 * signal must take the phone out of the zone first, and that crossing is its own alert.
 *
 * A-46 (owner decision 2026-11-10) puts one more arm in front of that: a confirmed Motion outside a
 * safe zone is treated as a snatch, and [SnatchCoordinator] locks the screen and opens the owner's
 * proof window. When it takes the event, no photo or fix is taken here — evidence starts when the
 * window ends — so this responder returns instead of capturing. Movement with the snatch guard
 * switched off keeps the evidence-only response below exactly as it was. A challenge the phone cannot
 * open (no secure lock, no permission to close the screen) is a third case: it stops silently instead
 * of sending the immediate alert the window exists to prevent.
 */
object TableModeResponder {
    private const val TAG = "TableModeResponder"

    private val handler = Handler(Looper.getMainLooper())

    /** How long the siren is allowed to sound before it stops itself, if nothing else stops it. */
    private const val SIREN_MAX_MS = 30_000L

    /** The grace step of a waiting response. */
    private var pending: Runnable? = null

    private var unlockReceiver: BroadcastReceiver? = null

    fun onMotionConfirmed(context: Context, eventId: String) {
        val app = context.applicationContext
        // Owner decision 2026-12-01: a confirmed snatch closes the screen at the first moment it is
        // known, never after the owner's response plan has waited. The grace window exists so that
        // picking your own phone up does nothing; a measured snatch is the opposite case, and making
        // it wait up to thirty seconds is thirty seconds with the screen open in a thief's hand.
        //
        // Owner correction 2026-12-04: the confirmation itself is the trigger. Waiting for the
        // signature's follow-up window left the screen open for seconds more, and a lift that did not
        // match the signature skipped the challenge entirely and sent at once.
        //
        // Owner decision 2026-12-03: the answer is three-valued. A phone that wanted to challenge but
        // could not (no secure lock, no force-lock permission) must stop here; falling through to the
        // response plan sends the alert at once, which is exactly what the proof window prevents.
        when (SnatchCoordinator.begin(app, eventId)) {
            SnatchPolicy.BeginOutcome.OWNED -> return
            SnatchPolicy.BeginOutcome.REFUSED -> {
                Log.w(
                    TAG,
                    "the snatch challenge was refused: the screen could not be closed or no " +
                        "credential can prove ownership, so nothing is sent",
                )
                return
            }

            SnatchPolicy.BeginOutcome.NOT_APPLICABLE -> Unit
        }
        val settings = ProtectionSettingsStore(app).load()
        val plan = MotionResponsePlan.of(settings.motionResponse).let { chosen ->
            // P2-12 (owner decision 2026-12-09): table mode is Pro; the free plan's confirmed
            // motions stay on the silent evidence plan whatever was stored before a downgrade.
            if (com.shieldra.billing.TierGate.allowsTableMode(settings.tier)) chosen
            else MotionResponsePlan(sirenNow = false, waitForOwnerUnlock = false, sirenAfterGrace = false)
        }
        if (plan.waitForOwnerUnlock) {
            scheduleAfterGrace(app, eventId, settings.motionGraceSeconds)
        } else {
            fire(app, eventId, afterGrace = false)
        }
    }

    /**
     * Strict snatch-lock mode (owner decision 2026-12-12): the measured gesture has already judged
     * this confirmed movement. A match opens the challenge exactly like [onMotionConfirmed]; an
     * ordinary movement — walking, a bus ride, lifting the phone from a table — takes the owner's
     * response plan without ever opening it, so it records evidence without locking.
     */
    fun onMotionConfirmedAfterStrictGate(context: Context, eventId: String, signatureSnatch: Boolean) {
        if (signatureSnatch) {
            onMotionConfirmed(context, eventId)
            return
        }
        val app = context.applicationContext
        val settings = ProtectionSettingsStore(app).load()
        val chosen = MotionResponsePlan.of(settings.motionResponse)
        val plan = chosen.let { chosen ->
            if (com.shieldra.billing.TierGate.allowsTableMode(settings.tier)) chosen
            else MotionResponsePlan(sirenNow = false, waitForOwnerUnlock = false, sirenAfterGrace = false)
        }
        if (plan.waitForOwnerUnlock) {
            scheduleAfterGrace(app, eventId, settings.motionGraceSeconds, challengeAllowed = false)
        } else {
            fire(app, eventId, afterGrace = false, challengeAllowed = false)
        }
    }

    @Synchronized
    private fun scheduleAfterGrace(
        context: Context,
        eventId: String,
        graceSeconds: Int,
        challengeAllowed: Boolean = true,
    ) {
        cancel(context)
        registerUnlockCancel(context)
        val runnable = Runnable {
            pending = null
            unregisterUnlockCancel(context)
            fire(context, eventId, afterGrace = true, challengeAllowed = challengeAllowed)
        }
        pending = runnable
        handler.postDelayed(
            runnable,
            graceSeconds
                .coerceIn(MotionResponsePlan.MIN_GRACE_SECONDS, MotionResponsePlan.MAX_GRACE_SECONDS)
                .toLong() * 1000L,
        )
    }

    private fun fire(
        context: Context,
        eventId: String,
        afterGrace: Boolean,
        challengeAllowed: Boolean = true,
    ) {
        // P4-25: the grace window outlives the decision that opened it. The owner can switch the
        // Motion guard off (or protection off) while it waits, and `applySettings` does not cancel
        // this response — it only stops the monitor. So the switch and the armed flag are read here,
        // where the response acts, the same way the tracking tick, the countdown and the battery
        // receiver read theirs.
        val settings = ProtectionSettingsStore(context).load()
        if (!settings.armed || !settings.motionEnabled) {
            Log.i(TAG, "the response is dropped: the Motion guard or protection itself is off")
            return
        }
        // P4-32: the response itself is re-read here too. The window can be thirty seconds long, and
        // the Protection screen saves straight to the store, so an owner who switched the response to
        // SILENT inside the window must not still get the siren he just turned off. `afterGrace` says
        // which half of the plan applies now; it never carries what the plan was.
        val plan = MotionResponsePlan.of(settings.motionResponse).let { chosen ->
            // P2-12 (owner decision 2026-12-09): table mode is Pro; the free plan's confirmed
            // motions stay on the silent evidence plan whatever was stored before a downgrade.
            if (com.shieldra.billing.TierGate.allowsTableMode(settings.tier)) chosen
            else MotionResponsePlan(sirenNow = false, waitForOwnerUnlock = false, sirenAfterGrace = false)
        }
        val siren = if (afterGrace) plan.sirenAfterGrace else plan.sirenNow
        // A Motion confirmed inside a fresh safe zone is the owner at home or at work, not a snatch:
        // the siren and the message are nuisance there (owner decision 2026-11-08). The response is
        // read at fire time, after any grace window, so a phone that has left the zone by then is loud
        // again; the capture below still runs, because the event and its photo remain evidence.
        //
        // Owner correction 2026-12-04: the strict zone question joins the freshness rule here. A stale
        // inside reading, or one taken before the zone guard was switched off, is still the owner's own
        // home, and nothing may be sent from it. The capture stays local, as it did before.
        val quiet = ProtectionRuntime.quietInSafeZone(context)
        val knownSafe = ProtectionRuntime.insideKnownSafeZone(context)
        // A-46: outside a known safe zone a confirmed Motion is a snatch. The coordinator locks the
        // screen and owns the event from here; the camera waits, because a thief running with the
        // phone is not a subject worth photographing at the second of the theft. This is asked before
        // the siren on purpose (owner decision 2026-12-01): the grab is answered by closing the screen,
        // and the alarm that comes with the challenge is the coordinator's own, so a snatch never
        // spends the response plan's siren before the screen is shut.
        //
        // Owner decision 2026-12-03: a refusal is not a fall-through. If the challenge wanted to open
        // and could not, the phone sends nothing at all; the alternative is the immediate alert the
        // proof window exists to prevent.
        if (challengeAllowed) {
            when (SnatchCoordinator.begin(context, eventId)) {
                SnatchPolicy.BeginOutcome.OWNED -> return
                SnatchPolicy.BeginOutcome.REFUSED -> {
                    Log.w(
                        TAG,
                        "the delayed snatch challenge was refused: nothing is sent instead of an " +
                            "immediate alert",
                    )
                    return
                }

                SnatchPolicy.BeginOutcome.NOT_APPLICABLE -> Unit
            }
        }
        if (siren && !quiet && !knownSafe) {
            // The bound lives inside Siren, not in a handler here: a posted stop dies with the
            // process, while the alarm stream keeps sounding. Siren.scheduleAutoStop survives it.
            Siren.start(context, SIREN_MAX_MS)
        }
        // A live (armed) protection service attaches the photo and fix to the Motion incident, or keeps
        // the request for its next free moment; only when neither is possible does the guard's own text
        // alert go out, so the owner always hears about it — unless the phone is quietly at home, where
        // there is nothing to hear.
        if (!ProtectionService.captureForEvent(eventId, SecurityEventType.MOTION_CONFIRMED_EVENT)) {
            if (!quiet && !knownSafe) AlertRuntime.alert(context, AlertKind.MOTION, eventId)
        }
    }

    /** The owner unlocking during the grace window cancels the whole response. */
    @Synchronized
    private fun registerUnlockCancel(context: Context) {
        if (unlockReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                cancel(ctx.applicationContext)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            unlockReceiver = receiver
        }
    }

    private fun unregisterUnlockCancel(context: Context) {
        unlockReceiver?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
        unlockReceiver = null
    }

    /** Stops a pending grace response and silences the siren (owner unlocked, or a disarm). */
    @Synchronized
    fun cancel(context: Context) {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
        unregisterUnlockCancel(context)
        Siren.stop(context)
    }
}
