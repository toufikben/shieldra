package com.shieldra.protection

import android.content.Context
import android.util.Log
import com.shieldra.app.ShieldraApp
import com.shieldra.runtime.MotionMonitoringStartDecision
import com.shieldra.runtime.MotionRuntime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The app-process handle for the protection guards: where the UI reads whether protection is armed,
 * and how arming or disarming reaches the service, the countdown and the stored flag (A-33). It
 * holds no Android state of its own — the single source of truth is the stored `armed` flag, which boot
 * recovery also reads, so what the UI shows and what a reboot restores can never disagree.
 *
 * Every write of that flag is mirrored to device-protected storage ([BootFlags]) in the same breath,
 * because a phone that restarts and stays locked cannot read the real one — and the guards have to be
 * able to tell the owner that the reboot interrupted them (audit E-2).
 */
object ProtectionRuntime {
    private val armedState = MutableStateFlow(false)

    /** The only Flow a screen renders the armed/disarmed state from. */
    val armed: StateFlow<Boolean> = armedState.asStateFlow()

    /** Re-reads the stored flag; called when a protection screen appears. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val armed = ProtectionSettingsStore(app).load().armed
        armedState.value = armed
        // The mirror catches up here too, so an arm made before BootFlags existed is not lost forever.
        runCatching { BootFlags(app).sync(armed) }
    }

    /**
     * Arms protection: the permissions and device-admin consent are the screen's job and must be in
     * place first. This records the armed flag, starts the service (which begins the battery/SIM
     * guards), and starts the countdown if the owner enabled it.
     *
     * The SIM baseline is taken from the cards actually in the phone at this moment (audit §5.11):
     * arming is the owner saying "watch for anything other than these", so a baseline left over from
     * a card they replaced months ago must not turn an honest re-arm into a permanent alarm.
     *
     * A-43: Motion is started here, beside the lock and SIM guards, when the owner left it on — it is
     * no longer a separate opt-in a second start button has to remember. A refusal (no notification
     * permission, no storage) still leaves arming intact, but it is returned to the caller so the
     * screen can state the reason instead of only writing it to the log.
     *
     * [choices] are the switches the owner is looking at when they press Arm. Arming saves them
     * first, because a toggle the owner flipped on the screen and an Arm pressed below it are one
     * instruction: without this the stored toggle (often the old one) decided whether Motion started,
     * which is exactly the "I turned it on and armed, yet nothing started" report of 2026-11-08.
     * `save` deliberately ignores the armed flag (A-44 keeps it single-writer), so this can never arm
     * or disarm anything by itself.
     *
     * @return the Motion start decision when the owner left the guard on, or null when it is off.
     */
    fun arm(context: Context, choices: ProtectionSettings? = null): MotionMonitoringStartDecision? {
        val app = context.applicationContext
        val store = ProtectionSettingsStore(app)
        choices?.let { store.save(it) }
        store.setArmed(true)
        runCatching { BootFlags(app).sync(true) }
        runCatching { SimGuard(app).rebaseline() }
        ProtectionService.arm(app)
        // The patrol is armed alongside the guards, not by them: it is the only thing that can notice
        // the service stopped stamping checks (audit development أ).
        runCatching { GuardWatchdog.schedule(app) }
        if (store.load().countdownEnabled) CountdownScheduler.start(app)
        val motionDecision = startMotionIfEnabled(app)
        armedState.value = true
        return motionDecision
    }

    /**
     * Starts Motion for the stored choice, for a screen that has just saved it. Returns null when the
     * owner has the guard off; otherwise the decision is the same one arming would have produced, so
     * the screen can surface a refusal instead of leaving the owner with a guard that looks on.
     */
    fun startMotionIfEnabled(context: Context): MotionMonitoringStartDecision? {
        val app = context.applicationContext
        if (!ProtectionSettingsStore(app).load().motionEnabled) return null
        return startMotion(app)
    }

    /** Starts the Motion guard when the platform facts allow it; the claim itself stays the service's. */
    private fun startMotion(app: Context): MotionMonitoringStartDecision {
        val storageInstalled = (app as? ShieldraApp)?.installedStorage != null
        val decision = MotionRuntime.startMonitoring(app, storageInstalled)
        when (decision) {
            MotionMonitoringStartDecision.MayStartMonitoring -> Unit
            MotionMonitoringStartDecision.AskForNotificationPermission ->
                Log.i(TAG, "protection is armed; the Motion guard waits for the notification permission")
            is MotionMonitoringStartDecision.DoNotStartMonitoring ->
                Log.w(TAG, "protection is armed but the Motion guard did not start: ${decision.reason}")
        }
        return decision
    }

    /**
     * Disarms everything: clears the flag, stops the service, cancels the countdown, and forgets the
     * captures that were still waiting. The last part is the point — a queued request to photograph
     * whoever holds the phone must not outlive the owner's decision to stop watching.
     */
    fun disarm(context: Context) {
        val app = context.applicationContext
        ProtectionSettingsStore(app).setArmed(false)
        ProtectionService.stop(app)
        CountdownScheduler.cancel(app)
        // A-46: an open snatch ends with the protection it belongs to. The demand notice, the alarm,
        // the vibration and the ladder alarm all stop here, and nothing restarts the countdown after
        // an explicit disarm.
        runCatching { SnatchCoordinator.cancel(app) }
        // A-43: the Motion guard stops with the guards it belongs to, and a grace response still
        // waiting must not siren or lock a phone the owner just chose to stop watching.
        MotionRuntime.stopMonitoring(app)
        runCatching { TableModeResponder.cancel(app) }
        runCatching {
            // The owner chose silence; a patrol that kept waking to report it would be a defect.
            GuardWatchdog.cancel(app)
            // A-45 D2: the safe-zone tick feeds the quiet decision and the snatch-lock zone gate, so it
            // stops with the guards, and the last reading is dropped — a phone that was at home while
            // armed must not be assumed at home for the next arming, which could be months and a
            // different city later.
            GeofenceTicker.cancel(app)
            ZoneStateStore(app).clear()
            BootFlags(app).sync(false)
            PendingCaptures(app).clear()
            PendingCaptureReceiver.cancel(app)
        }
        armedState.value = false
    }

    /**
     * Records the owner's Motion-guard choice without touching the other guards (A-43). The dashboard
     * and the settings screen show the same guard, so a live start or stop there must also decide
     * what the next arming and the next reboot do.
     */
    fun setMotionEnabled(context: Context, enabled: Boolean) {
        val store = ProtectionSettingsStore(context.applicationContext)
        store.save(store.load().copy(motionEnabled = enabled))
    }

    /** The owner's safe zones (A-36). */
    fun zones(context: Context): List<SafeZone> =
        ProtectionSettingsStore(context.applicationContext).safeZones()

    fun geofenceEnabled(context: Context): Boolean =
        ProtectionSettingsStore(context.applicationContext).load().geofenceEnabled

    /**
     * The Map switch is the same instruction as saving the Protection screen: the alarm that keeps
     * the reading fresh — and with it the quiet decision and the snatch lock's zone gate — must start
     * from here too, because the service instance is already running and will not call its arm path
     * again. Switching the guard off cancels the alarm and drops the reading, so a place the owner
     * stopped trusting cannot keep the phone quiet later.
     */
    fun setGeofenceEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        val store = ProtectionSettingsStore(app)
        val updated = store.load().copy(geofenceEnabled = enabled)
        store.save(updated)
        if (enabled) {
            runCatching { GeofenceTicker.schedule(app, updated.geofenceIntervalMinutes) }
        } else {
            GeofenceTicker.cancel(app)
            ZoneStateStore(app).clear()
        }
    }

    /** P2-16 (owner decision 2026-12-09): the sampling cadence the Map screen now lets the owner pick. */
    fun setGeofenceInterval(context: Context, minutes: Int) {
        val app = context.applicationContext
        val store = ProtectionSettingsStore(app)
        val updated = store.load().copy(geofenceIntervalMinutes = minutes.coerceIn(1, 60))
        store.save(updated)
        if (updated.geofenceEnabled) {
            runCatching { GeofenceTicker.schedule(app, updated.geofenceIntervalMinutes) }
        }
    }

    /**
     * One safe-zone reading, for a switch the owner just flipped on the Map screen. Without it the
     * first reading would only come at the next alarm, so the quiet layer could stay off — or a stale
     * "outside" could keep it off — for a whole interval after the owner defined a home.
     */
    suspend fun sampleSafeZoneNow(context: Context) {
        ProtectionService.sampleSafeZoneNow(context.applicationContext)
    }

    /**
     * Marks the phone's current position as a safe zone. The fix is taken inside the protection
     * package (group-c/A-34), so the UI never touches location itself. Returns false if no fix.
     *
     * The same fix proves the phone is inside the place being created (the zone is centred on it), so
     * the reading is written at once: a home the owner just marked must be able to stay discreet now,
     * not only after the first alarm.
     */
    suspend fun addCurrentLocationAsZone(
        context: Context,
        name: String,
        radiusMeters: Double = SafeZone.DEFAULT_RADIUS_M,
    ): Boolean {
        val app = context.applicationContext
        val fix = LocationFix(app).current() ?: return false
        val store = ProtectionSettingsStore(app)
        val zones = store.safeZones().toMutableList()
        val label = name.ifBlank { SafeZoneLabels.nextDefaultName(zones) }
        zones.add(SafeZone(label, GeofenceLogic.Zone(fix.latitude, fix.longitude, radiusMeters)))
        store.setSafeZones(zones)
        ZoneStateStore(app).write(inside = true, atMs = System.currentTimeMillis())
        runCatching { GeofenceTicker.schedule(app, store.load().geofenceIntervalMinutes) }
        return true
    }

    /**
     * Removes exactly the place the owner tapped (G-11). Removal used to match on the name alone, so
     * two zones that happened to share one were both deleted from a single row.
     */
    fun removeZone(context: Context, zone: SafeZone) {
        val app = context.applicationContext
        val store = ProtectionSettingsStore(app)
        val remaining = store.safeZones().filterNot { it == zone }
        store.setSafeZones(remaining)
        // The reading was judged against the zones that existed when it was taken, and one of them is
        // gone now. Clearing it means full strength until a fresh reading exists — the safe direction —
        // instead of a remembered "inside" that may have been the deleted zone.
        ZoneStateStore(app).clear()
        if (remaining.isEmpty()) {
            // There is nothing left to be inside of; nothing should keep sampling either.
            GeofenceTicker.cancel(app)
        }
    }

    /**
     * Applies changed guard settings and re-arms the countdown to match. The armed flag is read back
     * from storage instead of taken from [settings]: a screen's snapshot can be older than the arm
     * made from its own top button, and a Save must never decide whether protection runs (A-44).
     */
    fun applySettings(context: Context, settings: ProtectionSettings) {
        val app = context.applicationContext
        val store = ProtectionSettingsStore(app)
        store.save(settings)
        // Owner decision 2026-12-09 (3-أ): saving the protection screen with the zone guard off
        // drops the last "inside" reading exactly as the Map switch does — otherwise a stale
        // reading keeps vouching for a place the owner stopped trusting. The freshness semantics
        // of insideKnownSafeZone stay untouched (owner decision 2026-12-03).
        if (!settings.geofenceEnabled) {
            runCatching { ZoneStateStore(app).clear() }
        }
        val armed = store.load().armed
        runCatching { BootFlags(app).sync(armed) }
        if (armed && settings.countdownEnabled) {
            CountdownScheduler.start(app)
        } else {
            CountdownScheduler.cancel(app)
        }
        // Arming from the settings screen has to arm the patrol with it, and turning protection off has
        // to stop the patrol asking about a guard the owner switched off on purpose.
        runCatching { if (armed) GuardWatchdog.schedule(app) else GuardWatchdog.cancel(app) }
        // A-45 D2: the safe-zone tick is armed beside the guards, from here as well as from the service,
        // because the owner can turn the zone guard on while protection is already running. schedule()
        // refuses and clears when the zone guard is off or the phone is disarmed, so calling it on every
        // Save is safe—and it is the only way a zone switch made from the settings screen starts ticking.
        runCatching { GeofenceTicker.schedule(app, settings.geofenceIntervalMinutes) }
        // A-46: switching the snatch guard off is an instruction about the incident already open, not
        // only about the next one. It ends without restarting the countdown — the owner is on this
        // screen, so a periodic signal must not start speaking over their own Save.
        if (!settings.snatchLockEnabled) runCatching { SnatchCoordinator.cancel(app) }
        // P4-25: the same for the Motion guard. A grace response already waiting must not sound the
        // siren and take a photo for a guard the owner just switched off on this screen.
        if (!settings.motionEnabled) runCatching { TableModeResponder.cancel(app) }
        // P4-27: remote control is a live switch too. The service starts the poller when it starts, so
        // turning the switch on from this screen has to reach the instance that is already running —
        // otherwise the switch reads on over a bot that answers nothing until the next restart.
        runCatching { ProtectionService.syncRemoteControl(app) }
        if (!armed) {
            runCatching {
                PendingCaptures(app).clear()
                PendingCaptureReceiver.cancel(app)
            }
        }
    }

    /**
     * Whether the safe-zone sampler has a reading the quiet decision would still trust. False is the
     * fail-closed answer — no reading yet, one older than two intervals, or a clock that jumped
     * backwards — and false means the noisy layer keeps full strength, which is what the Map screen
     * tells the owner when they turn the zone guard on.
     */
    fun zoneReadingFresh(context: Context): Boolean {
        val app = context.applicationContext
        val minutes = ProtectionSettingsStore(app).load().geofenceIntervalMinutes
        val sample = ZoneStateStore(app).read() ?: return false
        return sample.isFresh(nowMs = System.currentTimeMillis(), staleAfterMs = GeofenceTicker.staleAfterMs(minutes))
    }

    /**
     * Whether the noisy layer (siren, countdown, Motion alert) should stay discreet right now. True
     * only inside a fresh safe-zone reading, with the zone guard on and a zone still defined; every
     * doubt means full strength (owner decision 2026-11-08). Evidence alerts — wrong unlock, SIM,
     * battery, leaving a zone — never ask this question, so they are never silenced by it.
     */
    fun quietInSafeZone(context: Context): Boolean {
        val app = context.applicationContext
        val store = ProtectionSettingsStore(app)
        val settings = store.load()
        val sample = ZoneStateStore(app).read() ?: return false
        val fresh = sample.isFresh(
            nowMs = System.currentTimeMillis(),
            staleAfterMs = GeofenceTicker.staleAfterMs(settings.geofenceIntervalMinutes),
        )
        return SafeZoneQuietPolicy.isQuiet(
            geofenceEnabled = settings.geofenceEnabled,
            hasZones = store.safeZones().isNotEmpty(),
            readingFresh = fresh,
            inside = sample.inside,
        )
    }

    /**
     * Whether the phone is known to be inside one of the owner's zones, for the snatch guard only.
     *
     * Owner decision 2026-12-03: this question deliberately ignores the zone guard's switch and the
     * reading's age. A stale reading is not proof of being outside, and switching the guard off must
     * not turn the owner's own home into a place where a bump locks the phone. Only a reading that
     * says outside — or no zone left to be inside of — allows the lock.
     */
    fun insideKnownSafeZone(context: Context): Boolean {
        val app = context.applicationContext
        val sample = ZoneStateStore(app).read() ?: return false
        return SafeZoneQuietPolicy.blocksSnatch(
            hasZones = ProtectionSettingsStore(app).safeZones().isNotEmpty(),
            readingInside = sample.inside,
        )
    }

    private const val TAG: String = "ProtectionRuntime"
}
