package com.shieldra.protection

import android.content.Context
import com.shieldra.app.R
import com.shieldra.app.ShieldraApp
import com.shieldra.app.presentation.guard.eventStateLabelRes
import com.shieldra.delivery.AlertKind
import com.shieldra.delivery.AlertRuntime
import com.shieldra.domain.PanicActivation
import com.shieldra.domain.PanicIncidentCoordinator
import com.shieldra.domain.SecurityEvent
import com.shieldra.domain.SecurityEventType
import com.shieldra.notification.LocalEventNotifier
import kotlinx.coroutines.runBlocking

/**
 * One silent panic press, from wherever it was pressed.
 *
 * The dashboard button and the ongoing notice's action must mean the same thing, so both call here.
 * What that meaning is, in the owner's terms:
 *
 *  - the event is persisted first, through [PanicIncidentCoordinator], and nothing about the press is
 *    shown on screen (A-7, A-28);
 *  - the same press reaches the owner's channels through [AlertRuntime] and the camera is asked for
 *    evidence, exactly as a dashboard press does;
 *  - it makes no sound. The panic path is the one place where a sound would give the person holding
 *    the phone the thing the press exists to avoid.
 *
 * A press that could not be stored is reported as a rejection and nothing else happens: an alert
 * about an event that does not exist would be a claim with no evidence behind it.
 */
object PanicTrigger {

    /** What a press produced, so the caller can tell the owner when it was refused. */
    sealed interface Outcome {
        data class Recorded(
            val event: SecurityEvent,
            val activationCount: Int,
            val boundToActive: Boolean,
            /**
             * The local notification result. A local post is never called "delivered" (A-6); a
             * missing notification never undoes the persisted event.
             */
            val post: com.shieldra.notification.LocalPostResult?,
        ) : Outcome

        /** Nothing was stored; [reason] is the coordinator's, for the log and the snackbar. */
        data class Rejected(val reason: String) : Outcome
    }

    /**
     * Runs one press.
     *
     * Blocking on purpose: this is called from a `BroadcastReceiver` (the permanent notice action),
     * which must finish its small amount of work before the system reclaims it. The dashboard wraps
     * it in its own coroutine instead of calling it on the main thread.
     *
     * Returns [Outcome.Rejected] when storage is not installed yet, which is the honest answer: the
     * app has nowhere to put the event, so it must not pretend it has one.
     */
    fun press(context: Context): Outcome {
        val app = context.applicationContext as? ShieldraApp
        val storage = app?.installedStorage
            ?: return Outcome.Rejected("storage is not installed yet")

        val activation = runBlocking {
            PanicIncidentCoordinator(repository = storage.eventRepository).activate()
        }

        val event = when (activation) {
            is PanicActivation.Recorded -> activation.event
            is PanicActivation.BoundToActive -> activation.event
            is PanicActivation.Rejected -> return Outcome.Rejected(activation.reason)
        }
        val count = when (activation) {
            is PanicActivation.Recorded -> activation.activationCount
            is PanicActivation.BoundToActive -> activation.activationCount
            is PanicActivation.Rejected -> 0
        }
        val id = event.id.value.toString()

        // The silent local notice the dashboard press posts, built from the same resources so the
        // wording cannot drift between an in-app press and one made from the shade.
        val post = runCatching {
            LocalEventNotifier(context.applicationContext).postSecurityEvent(
                eventId = id,
                statusLabel = context.getString(eventStateLabelRes(event.state)),
                title = context.getString(R.string.event_title_panic),
                silent = true,
            )
        }.getOrNull()

        // Evidence and the owner's channels: the same pair a dashboard press rings, in the same
        // order — the event exists first, so the capture has something to attach to.
        reachOwner(context.applicationContext, id)

        return Outcome.Recorded(
            event = event,
            activationCount = count,
            boundToActive = activation is PanicActivation.BoundToActive,
            post = post,
        )
    }

    /**
     * What a stored panic event must always reach: the camera evidence and the owner's channels.
     *
     * Shared with the dashboard, which persists the event through the coordinator the review gate
     * requires to live in the NavHost. Until this was shared, the dashboard press only rang the
     * alert and never asked for evidence — the same press meant two different things depending on
     * where it was made. Order matters: the event exists before the capture is asked for.
     */
    fun reachOwner(context: Context, eventId: String) {
        ProtectionService.requestCaptureForEvent(
            context.applicationContext,
            eventId,
            SecurityEventType.PANIC_ACTIVATION,
        )
        AlertRuntime.alert(context.applicationContext, AlertKind.PANIC, eventId)
    }
}
