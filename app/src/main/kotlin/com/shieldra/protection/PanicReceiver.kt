package com.shieldra.protection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * The ongoing notice's silent-panic button.
 *
 * Owner decision 2026-12-07: the panic press must be reachable without unlocking the phone, and the
 * notification shade is the one place that is always available. The press itself is identical to the
 * dashboard's — it goes through [PanicTrigger], so it persists the event first, asks for evidence and
 * reaches the owner's channels, and shows nothing on the phone.
 *
 * Why a separate receiver rather than an action on [ProtectionService]: the service may not be alive
 * when the button is pressed, and a broadcast wakes only this small receiver instead of starting a
 * foreground service that has no work to do.
 *
 * The ongoing notice is VISIBILITY_SECRET, so this action is only reachable on an unlocked phone.
 * That is the same protection the countdown's snooze and reset already rely on.
 */
class PanicReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PANIC) return
        val appContext = context.applicationContext
        // The press must never block the main thread long enough to be reclaimed, so the work runs on
        // a short-lived background thread that the system still treats as part of this delivery.
        val pending = goAsync()
        Thread({
            try {
                when (val outcome = PanicTrigger.press(appContext)) {
                    is PanicTrigger.Outcome.Recorded -> Log.i(
                        TAG,
                        "silent panic recorded from the notice (${outcome.event.id}), " +
                            "activation ${outcome.activationCount}",
                    )
                    is PanicTrigger.Outcome.Rejected -> Log.e(
                        TAG,
                        "silent panic from the notice was not recorded: ${outcome.reason}",
                    )
                }
            } finally {
                pending.finish()
            }
        }, "shieldra-panic-notice").start()
    }

    companion object {
        private const val TAG = "PanicReceiver"

        /** The notice's silent-panic action. */
        const val ACTION_PANIC = "com.shieldra.protection.PANIC_FROM_NOTICE"

        /** A stable request code, so a re-posted notice reuses the same PendingIntent. */
        const val PANIC_REQUEST = 20_015
    }
}
