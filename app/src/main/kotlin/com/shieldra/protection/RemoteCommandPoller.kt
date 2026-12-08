package com.shieldra.protection

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.util.Log
import com.shieldra.app.R
import com.shieldra.delivery.DeliverySettingsStore
import com.shieldra.delivery.TelegramCommandClient
import kotlinx.coroutines.runBlocking

/**
 * Lets the owner control a stolen phone from their own Telegram chat (A-33 next stage). While
 * protection is armed and the owner turned this on, it long-polls the bot for commands and acts on
 * them — but only on messages from the owner's own chat id, so nobody else can drive the phone:
 *
 *  - `/locate` — reply with a live location pin.
 *  - `/track on` / `/track off` — start or stop a repeating location stream.
 *  - `/photo`  — take a front-camera photo and reply with it.
 *  - `/alarm` / `/stopalarm` — sound or silence the loud siren.
 *  - `/status` — reply with battery, network and armed state.
 *
 * It runs on one daemon thread and stops the moment protection is disarmed, the option is turned
 * off, or the plan no longer allows remote commands. Nothing is shown on the phone.
 */
class RemoteCommandPoller(context: Context) {
    private val app = context.applicationContext

    @Volatile
    private var worker: Thread? = null

    @Volatile
    private var trackWorker: Thread? = null

    @Synchronized
    fun start() {
        // P4-28: a finished thread is not a running one. `loop()` returns on its own in ordinary
        // cases — Telegram not set up yet, a disarm, the switch off, a lapsed plan — and a field that
        // kept naming that thread made every later start a no-op for the rest of the process. The
        // thread clears the field itself when it leaves, and this check covers the window between.
        if (worker?.isAlive == true) return
        val thread = Thread({
            try {
                loop()
            } finally {
                synchronized(this@RemoteCommandPoller) {
                    if (worker === Thread.currentThread()) worker = null
                }
            }
        }, "shieldra-remote").apply { isDaemon = true }
        worker = thread
        thread.start()
    }

    @Synchronized
    fun stop() {
        worker?.interrupt()
        worker = null
        stopTrack()
    }

    /**
     * Whether the loop may keep running. It asks the plan as well as the switch, because a tier is
     * not fixed for the life of this process: `PlayProStore` rewrites it whenever Google Play
     * answers, and nothing restarts the service when it does. Asking only armed + switch would let a
     * subscription that lapsed mid-run keep obeying `/photo`, `/alarm` and `/track` (P4-20).
     */
    private fun active(): Boolean = ProtectionSettingsStore(app).load().let {
        it.armed &&
            it.remoteCommandsEnabled &&
            com.shieldra.billing.TierGate.allowsRemote(it.tier)
    }

    /**
     * A chat id saved before validation existed may be a @username. Telegram updates always carry the
     * numeric id, so such a value matches nothing and every command is dropped silently — the log is
     * the only place the owner will ever hear about it without opening the Alert channels screen.
     */
    private fun logIfChatIdNotNumeric(chatId: String) {
        if (!NUMERIC_CHAT_ID.matches(chatId.trim())) {
            Log.w(TAG, "the saved Telegram chat id is not a numeric id; remote commands will not match any chat. Fix it under Alert channels.")
        }
    }

    private fun loop() {
        val initial = DeliverySettingsStore(app).load()
        if (!initial.telegramEnabled || !initial.telegram.isComplete) return
        logIfChatIdNotNumeric(initial.telegram.chatId)
        var client = TelegramCommandClient(initial.telegram)
        var ownerChat = initial.telegram.chatId.trim()
        // P2-4: one command per update. Telegram redelivers an update whose offset it never saw
        // confirmed, and this poller re-reads its offset after a restart; without the guard the same
        // `/alarm` or `/track on` would run twice from one message.
        val replayGuard = RemoteCommandReplayGuard()
        // Skip the backlog so a command sent before arming is not acted on now.
        var offset = client.poll(0, timeoutSeconds = 0)?.lastOrNull()?.let { it.updateId + 1 } ?: 0L
        while (!Thread.currentThread().isInterrupted && active()) {
            // P4-30: the credentials are read again on every turn of the loop. A mistyped token or chat
            // id that the owner corrects in Alert channels is saved while this thread is alive, and
            // `start()` refuses to make a second thread (P4-28), so nothing else could ever pick it up:
            // the poller would keep talking to a bot that was never his and ignoring his own chat.
            val current = DeliverySettingsStore(app).load()
            if (!current.telegramEnabled || !current.telegram.isComplete) {
                Log.i(TAG, "the bot credentials were withdrawn while remote control ran: stopping")
                return
            }
            if (current.telegram != initial.telegram) {
                client = TelegramCommandClient(current.telegram)
                ownerChat = current.telegram.chatId.trim()
                logIfChatIdNotNumeric(current.telegram.chatId)
                // A different bot has its own update ids, so an offset from the old one means nothing.
                offset = client.poll(0, timeoutSeconds = 0)?.lastOrNull()?.let { it.updateId + 1 } ?: 0L
                Log.i(TAG, "the bot credentials changed: the poller is using the new ones")
            }
            val updates = client.poll(offset, timeoutSeconds = 25) ?: continue
            for (update in updates) {
                offset = update.updateId + 1
                if (update.chatId != ownerChat) continue
                if (!replayGuard.claim(update.updateId)) {
                    Log.i(TAG, "an update was already carried out and is not repeated: ${update.updateId}")
                    continue
                }
                runCatching { execute(client, ownerChat, update.text) }
                    .onFailure { Log.w(TAG, "command failed: ${it.message}") }
            }
        }
    }

    private fun execute(client: TelegramCommandClient, chat: String, raw: String) {
        // Strip a trailing @botname and any arguments; "/photo@MyBot" -> "/photo".
        val command = RemoteCommand.parse(raw)
        when (command.verb) {
            "/track" -> {
                if (command.argument == "off") {
                    stopTrack()
                    client.replyText(chat, TelegramReplies.trackOff(app))
                } else {
                    startTrack(client, chat)
                    client.replyText(chat, TelegramReplies.trackOn(app))
                }
            }
            "/locate" -> {
                val fix = runBlocking { LocationFix(app).current() }
                if (fix != null) client.replyLocation(chat, fix.latitude, fix.longitude, fix.accuracyMeters)
                else client.replyText(chat, TelegramReplies.noLocation(app))
            }
            "/photo" -> {
                val jpeg = runBlocking { CameraCapture(app).capture() }
                if (jpeg != null) client.replyPhoto(chat, jpeg, TelegramReplies.text(app, R.string.telegram_status_header))
                else client.replyText(chat, TelegramReplies.noPhoto(app))
            }
            "/alarm" -> {
                Siren.start(app, REMOTE_ALARM_MAX_MS)
                client.replyText(chat, TelegramReplies.alarmOn(app))
            }
            "/stopalarm" -> {
                Siren.stop(app)
                client.replyText(chat, TelegramReplies.alarmOff(app))
            }
            "/status" -> client.replyText(chat, status())
            "/lost" -> {
                val settings = ProtectionSettingsStore(app).load()
                LostNotice.show(app, settings.ownerContact, settings.lostMessage)
                client.replyText(chat, TelegramReplies.lostShown(app))
            }
            "/found" -> {
                LostNotice.hide(app)
                client.replyText(chat, TelegramReplies.lostCleared(app))
            }
            // P2-3 (owner decision 2026-11-27): the one command that cannot be undone. `/wipe` never
            // erases — it opens a window and answers with the one sentence that says so. Only
            // `/wipe confirm` inside that window erases, and `DeviceRemoteWipe` asks every gate again
            // at that moment, because the window can last ten minutes.
            "/wipe" -> client.replyText(chat, wipe(command.argument))
            else -> Unit // unknown command: ignore silently
        }
    }

    /** `/track on` streams a location pin every tracking-interval minutes until `/track off`. */
    @Synchronized
    private fun startTrack(client: TelegramCommandClient, chat: String) {
        // P4-28: same shape as `start`. This loop ends on its own when the plan or the switch says
        // no, and a field that kept naming that thread made `/track on` a permanent no-op.
        if (trackWorker?.isAlive == true) return
        val thread = Thread({
            try {
                while (!Thread.currentThread().isInterrupted && active()) {
                    val fix = runBlocking { LocationFix(app).current() }
                    if (fix != null) client.replyLocation(chat, fix.latitude, fix.longitude, fix.accuracyMeters)
                    // P4-31: the gap is recomputed every turn, the way the service's own trail does it
                    // (`ProtectionService.scheduleTrackingTick`): the owner can change the interval
                    // while this stream runs, and the battery widens it as it drains so the trail keeps
                    // reporting instead of draining the last charge in a burst.
                    val baseMinutes = ProtectionSettingsStore(app).load().trackingIntervalMinutes
                    val intervalMs = TrackingCadence.intervalMs(
                        baseMinutes,
                        batteryPercent(),
                        batteryCharging(),
                    )
                    try {
                        Thread.sleep(intervalMs)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
            } finally {
                synchronized(this@RemoteCommandPoller) {
                    if (trackWorker === Thread.currentThread()) trackWorker = null
                }
            }
        }, "shieldra-track").apply { isDaemon = true }
        trackWorker = thread
        thread.start()
    }

    @Synchronized
    private fun stopTrack() {
        trackWorker?.interrupt()
        trackWorker = null
    }

    /**
     * P2-3: the remote wipe, and the sentence that says what actually happened.
     *
     * The switch is asked first and on its own. It is a separate setting from remote control, so an
     * owner who turned on remote control but never turned on the erase gets a refusal here rather than
     * a window that cannot be completed — and no window is opened at all, so there is nothing to race.
     */
    private fun wipe(argument: String): String {
        val settings = ProtectionSettingsStore(app).load()
        if (!settings.remoteWipeEnabled) {
            return TelegramReplies.wipeOff(app)
        }
        if (!com.shieldra.billing.TierGate.allowsRemoteWipe(settings.tier)) {
            return TelegramReplies.wipeNoPlan(app)
        }
        val store = RemoteWipeStore(app)
        val now = System.currentTimeMillis()
        val decision = RemoteWipeRequest.decide(
            argument = argument,
            open = store.read(),
            nowMs = now,
            gatesOpen = DeviceRemoteWipe.gatesOpen(app),
            windowMs = RemoteWipeRequest.WINDOW_MS,
        )
        return when (decision) {
            is RemoteWipeRequest.Decision.Open -> {
                store.write(RemoteWipeRequest.Open(now, decision.expiresAtMs))
                val minutes = RemoteWipeRequest.WINDOW_MS / 60_000L
                TelegramReplies.wipeOpened(app, minutes)
            }
            RemoteWipeRequest.Decision.Erase -> when (val outcome = DeviceRemoteWipe.eraseIfConfirmed(app, now)) {
                DeviceRemoteWipe.Outcome.Erased -> {
                    store.clear()
                    TelegramReplies.wipeErasing(app)
                }
                is DeviceRemoteWipe.Outcome.Refused -> {
                    store.clear()
                    TelegramReplies.wipeRefused(app, outcome.reason)
                }
                is DeviceRemoteWipe.Outcome.Failed -> {
                    store.clear()
                    TelegramReplies.wipeFailed(app, outcome.reason)
                }
            }
            RemoteWipeRequest.Decision.Cancel -> {
                store.clear()
                TelegramReplies.wipeCancelled(app)
            }
            RemoteWipeRequest.Decision.Expired -> {
                store.clear()
                TelegramReplies.wipeExpired(app)
            }
            RemoteWipeRequest.Decision.NothingWaiting -> TelegramReplies.wipeNothingWaiting(app)
            RemoteWipeRequest.Decision.GatesClosed -> {
                store.clear()
                TelegramReplies.wipeGatesClosed(app)
            }
        }
    }

    private fun status(): String = TelegramReplies.status(app, batteryPercent(), networkText())

    private fun networkText(): String = when (network()) {
        "Wi-Fi" -> TelegramReplies.network(app, R.string.telegram_network_wifi)
        "mobile data" -> TelegramReplies.network(app, R.string.telegram_network_mobile)
        "other" -> TelegramReplies.network(app, R.string.telegram_network_other)
        "unknown" -> TelegramReplies.network(app, R.string.telegram_network_unknown)
        else -> TelegramReplies.network(app, R.string.telegram_network_offline)
    }

    /**
     * P4-31: the same battery read the service's own trail uses
     * (`ProtectionService.batteryPercent`), so both trails widen the gap identically as the phone
     * drains. Null when the platform cannot answer, which `TrackingCadence` treats as the base gap.
     */
    private fun batteryPercent(): Int? = runCatching {
        app.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }.getOrNull()?.takeIf { it in 0..100 }

    private fun batteryCharging(): Boolean = runCatching {
        app.getSystemService(BatteryManager::class.java)?.isCharging
    }.getOrNull() ?: false

    private fun network(): String {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return "unknown"
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return "offline"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "other"
        }
    }

    private companion object {
        const val TAG = "RemoteCommandPoller"
        /** Cap for the owner-initiated `/alarm` siren so a leaked token cannot loop it forever. */
        const val REMOTE_ALARM_MAX_MS = 120_000L
        val NUMERIC_CHAT_ID = Regex("-?[0-9]{3,}")
    }
}
