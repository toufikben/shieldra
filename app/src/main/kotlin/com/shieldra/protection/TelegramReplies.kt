package com.shieldra.protection

import android.content.Context
import androidx.annotation.StringRes
import com.shieldra.app.R

/**
 * The exact sentences the app sends to the owner's own Telegram chat.
 *
 * These are resources, not Kotlin string literals: Arabic is a separate translation, and a reply
 * typed here would reach an Arabic-speaking owner in English. Keeping them in one object also lets a
 * test check that every command and every /wipe outcome has a translated answer.
 */
internal object TelegramReplies {
    fun text(context: Context, @StringRes id: Int, vararg args: Any): String =
        context.getString(id, *args)

    fun trackOff(context: Context) = text(context, R.string.telegram_reply_track_off)
    fun trackOn(context: Context) = text(context, R.string.telegram_reply_track_on)
    fun noLocation(context: Context) = text(context, R.string.telegram_reply_no_location)
    fun noPhoto(context: Context) = text(context, R.string.telegram_reply_no_photo)
    fun alarmOn(context: Context) = text(context, R.string.telegram_reply_alarm_on)
    fun alarmOff(context: Context) = text(context, R.string.telegram_reply_alarm_off)
    fun lostShown(context: Context) = text(context, R.string.telegram_reply_lost_shown)
    fun lostCleared(context: Context) = text(context, R.string.telegram_reply_lost_cleared)

    fun wipeOff(context: Context) = text(context, R.string.telegram_reply_wipe_off)
    fun wipeNoPlan(context: Context) = text(context, R.string.telegram_reply_wipe_no_plan)
    fun wipeOpened(context: Context, minutes: Long) =
        text(context, R.string.telegram_reply_wipe_opened, minutes)
    fun wipeErasing(context: Context) = text(context, R.string.telegram_reply_wipe_erasing)
    fun wipeRefused(context: Context, reason: String) =
        text(context, R.string.telegram_reply_wipe_refused, reason)
    fun wipeFailed(context: Context, reason: String) =
        text(context, R.string.telegram_reply_wipe_failed, reason)
    fun wipeCancelled(context: Context) = text(context, R.string.telegram_reply_wipe_cancelled)
    fun wipeExpired(context: Context) = text(context, R.string.telegram_reply_wipe_expired)
    fun wipeNothingWaiting(context: Context) = text(context, R.string.telegram_reply_wipe_nothing_waiting)
    fun wipeGatesClosed(context: Context) = text(context, R.string.telegram_reply_wipe_gates_closed)

    fun status(context: Context, battery: Int?, network: String): String = buildString {
        append(text(context, R.string.telegram_status_header)).append('\n')
        append(text(context, R.string.telegram_status_armed)).append('\n')
        battery?.let {
            append(text(context, R.string.telegram_status_battery, it)).append('\n')
        }
        append(text(context, R.string.telegram_status_network, network))
    }

    fun network(context: Context, @StringRes id: Int) = text(context, id)
}
