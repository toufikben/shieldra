package com.shieldra.protection

import android.content.Context
import android.content.SharedPreferences

/**
 * Everything the owner configured for the protection guards (A-33), in app-private preferences the
 * backup rules already exclude. No secret lives here — the delivery secrets stay in their own
 * Keystore-sealed store. [armed] is the one fact boot recovery reads: it is true only while the
 * owner has protection switched on, so a reboot resumes exactly what the owner last chose.
 */
data class ProtectionSettings(
    val armed: Boolean = false,
    val lockEnabled: Boolean = true,
    val simEnabled: Boolean = true,
    val batteryEnabled: Boolean = true,
    val lockThreshold: Int = FailedUnlockCounter.DEFAULT_THRESHOLD,
    val batteryThreshold: Int = BatteryBreathLogic.DEFAULT_LEVEL,
    val countdownEnabled: Boolean = false,
    val countdownIntervalMs: Long = 60 * 60_000L,
    val motionResponse: MotionResponse = MotionResponse.SILENT,
    val motionGraceSeconds: Int = MotionResponsePlan.DEFAULT_GRACE_SECONDS,
    val retentionDays: Int = 30,
    val remoteCommandsEnabled: Boolean = false,
    /**
     * P2-3 (owner decision 2026-11-27): the power to erase this phone from the owner's own chat.
     *
     * It is a switch of its own and off by default. Turning on remote control must never turn on the
     * power to wipe: one is "answer my commands", the other is "make this phone irreversibly empty".
     */
    val remoteWipeEnabled: Boolean = false,
    val liveTrackingEnabled: Boolean = false,
    val trackingIntervalMinutes: Int = 2,
    val trackingDurationMinutes: Int = 30,
    val dualCameraEnabled: Boolean = false,
    val audioEnabled: Boolean = false,
    /**
     * Motion is a guard like the lock and SIM ones: on by default and started by arming (A-43). It
     * detects and alerts only; the Lock guard is the one that reacts to wrong unlock attempts.
     */
    val motionEnabled: Boolean = true,
    val audioSeconds: Int = AudioCapture.DEFAULT_SECONDS,
    val escalationEnabled: Boolean = false,
    val escalationThreshold: Int = EscalationPolicy.DEFAULT_THRESHOLD,
    val geofenceEnabled: Boolean = false,
    val geofenceIntervalMinutes: Int = 3,
    /**
     * A-46 (owner decision 2026-11-10): a confirmed snatch locks the screen and opens the ownership
     * window. On by default like the other guards; switching it off leaves Motion with its old
     * evidence-only response.
     */
    val snatchLockEnabled: Boolean = true,
    /** How often evidence leaves during the escalating ladder: five to thirty minutes. */
    val snatchIntervalMinutes: Int = SnatchPolicy.DEFAULT_INTERVAL_MINUTES,
    /**
     * Owner decision 2026-12-03: the siren is the owner's choice, and off by default. The challenge
     * always vibrates and shows the notice; the generated tone is added only when the owner asks for
     * it, so a snatch in a meeting or a sleeping house does not wake everyone unless they chose that.
     */
    val snatchSoundEnabled: Boolean = false,
    /**
     * Owner decision 2026-12-12: how a confirmed Motion may open the snatch lock. The strict mode
     * (default) opens it only on the measured signature, so ordinary movement — walking, a bus
     * ride, lifting the phone from a table — records evidence without locking; the confirmed mode
     * keeps the 2026-12-04 rule, locking on the confirmation itself.
     */
    val snatchLockMode: SnatchLockMode = SnatchLockMode.STRICT_SIGNATURE,
    val ownerContact: String = "",
    val lostMessage: String = "",
    /** The owner's plan; PREMIUM until real billing is wired, so nothing is locked during testing. */
    val tier: com.shieldra.billing.Tier = com.shieldra.billing.Tier.PREMIUM,
) : java.io.Serializable {
    /** What table-mode does when the phone is lifted: a silent capture, a loud siren, or a grace first. */
    enum class MotionResponse { SILENT, SIREN, GRACE_THEN_SIREN }

    /** How strict the snatch lock is about opening; see [snatchLockMode]. */
    enum class SnatchLockMode { STRICT_SIGNATURE, CONFIRMED_MOTION }
}

class ProtectionSettingsStore(context: Context) {
    /**
     * Until Play has said what the owner owns, an install starts on Free. P1-7 (owner decision
     * 2026-12-09, option B): the old sideload-keeps-Premium rule made every leaked APK a free Pro,
     * so Premium-by-default now exists only in debug builds, where testing needs it.
     */
    private val defaultTier: com.shieldra.billing.Tier =
        if (com.shieldra.billing.InstallSource.isGooglePlay(context.applicationContext)) {
            com.shieldra.billing.Tier.FREE
        } else if (com.shieldra.app.BuildConfig.DEBUG) {
            com.shieldra.billing.Tier.PREMIUM
        } else {
            com.shieldra.billing.Tier.FREE
        }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun load(): ProtectionSettings = ProtectionSettings(
        armed = prefs.getBoolean(KEY_ARMED, false),
        lockEnabled = prefs.getBoolean(KEY_LOCK, true),
        simEnabled = prefs.getBoolean(KEY_SIM, true),
        batteryEnabled = prefs.getBoolean(KEY_BATTERY, true),
        lockThreshold = prefs.getInt(KEY_LOCK_THRESHOLD, FailedUnlockCounter.DEFAULT_THRESHOLD),
        batteryThreshold = prefs.getInt(KEY_BATTERY_THRESHOLD, BatteryBreathLogic.DEFAULT_LEVEL),
        countdownEnabled = prefs.getBoolean(KEY_COUNTDOWN, false),
        countdownIntervalMs = prefs.getLong(KEY_COUNTDOWN_INTERVAL, 60 * 60_000L),
        motionResponse = runCatching {
            ProtectionSettings.MotionResponse.valueOf(
                prefs.getString(KEY_MOTION_RESPONSE, ProtectionSettings.MotionResponse.SILENT.name).orEmpty(),
            )
        }.getOrDefault(ProtectionSettings.MotionResponse.SILENT),
        motionGraceSeconds = prefs.getInt(KEY_MOTION_GRACE, MotionResponsePlan.DEFAULT_GRACE_SECONDS),
        retentionDays = prefs.getInt(KEY_RETENTION, 30),
        remoteCommandsEnabled = prefs.getBoolean(KEY_REMOTE, false),
        remoteWipeEnabled = prefs.getBoolean(KEY_REMOTE_WIPE, false),
        liveTrackingEnabled = prefs.getBoolean(KEY_TRACK, false),
        trackingIntervalMinutes = prefs.getInt(KEY_TRACK_INTERVAL, 2),
        trackingDurationMinutes = prefs.getInt(KEY_TRACK_DURATION, 30),
        dualCameraEnabled = prefs.getBoolean(KEY_DUAL_CAM, false),
        audioEnabled = prefs.getBoolean(KEY_AUDIO, false),
        motionEnabled = prefs.getBoolean(KEY_MOTION_ENABLED, true),
        audioSeconds = prefs.getInt(KEY_AUDIO_SECONDS, AudioCapture.DEFAULT_SECONDS),
        escalationEnabled = prefs.getBoolean(KEY_ESCALATION, false),
        escalationThreshold = prefs.getInt(KEY_ESCALATION_THRESHOLD, EscalationPolicy.DEFAULT_THRESHOLD),
        geofenceEnabled = prefs.getBoolean(KEY_GEOFENCE, false),
        geofenceIntervalMinutes = prefs.getInt(KEY_GEOFENCE_INTERVAL, 3),
        snatchLockEnabled = prefs.getBoolean(KEY_SNATCH_LOCK, true),
        snatchIntervalMinutes = prefs.getInt(KEY_SNATCH_INTERVAL, SnatchPolicy.DEFAULT_INTERVAL_MINUTES),
        snatchSoundEnabled = prefs.getBoolean(KEY_SNATCH_SOUND, false),
        snatchLockMode = runCatching {
            ProtectionSettings.SnatchLockMode.valueOf(
                prefs.getString(KEY_SNATCH_LOCK_MODE, ProtectionSettings.SnatchLockMode.STRICT_SIGNATURE.name).orEmpty(),
            )
        }.getOrDefault(ProtectionSettings.SnatchLockMode.STRICT_SIGNATURE),
        ownerContact = prefs.getString(KEY_OWNER_CONTACT, "").orEmpty(),
        lostMessage = prefs.getString(KEY_LOST_MESSAGE, "").orEmpty(),
        tier = runCatching {
            com.shieldra.billing.Tier.valueOf(prefs.getString(KEY_TIER, defaultTier.name).orEmpty())
        }.getOrDefault(defaultTier),
    )

    /**
     * Persists the owner's guard choices, never the armed flag: arming is [setArmed]'s alone. A
     * settings screen holds the snapshot it was composed with, and the live arm state can move
     * while it is open — saving that snapshot used to write `armed=false` over a running
     * protection (the service then stood down at its next heartbeat while the screen still said
     * "Armed"). The flag now has one writer, so a Save can change every guard but cannot disarm.
     */
    fun save(settings: ProtectionSettings) {
        prefs.edit()
            .putBoolean(KEY_LOCK, settings.lockEnabled)
            .putBoolean(KEY_SIM, settings.simEnabled)
            .putBoolean(KEY_BATTERY, settings.batteryEnabled)
            .putInt(KEY_LOCK_THRESHOLD, settings.lockThreshold.coerceIn(FailedUnlockCounter.MIN_THRESHOLD, FailedUnlockCounter.MAX_THRESHOLD))
            .putInt(KEY_BATTERY_THRESHOLD, settings.batteryThreshold.coerceIn(BatteryBreathLogic.MIN_LEVEL, BatteryBreathLogic.MAX_LEVEL))
            .putBoolean(KEY_COUNTDOWN, settings.countdownEnabled)
            .putLong(KEY_COUNTDOWN_INTERVAL, settings.countdownIntervalMs)
            .putString(KEY_MOTION_RESPONSE, settings.motionResponse.name)
            .putInt(KEY_MOTION_GRACE, settings.motionGraceSeconds.coerceIn(MotionResponsePlan.MIN_GRACE_SECONDS, MotionResponsePlan.MAX_GRACE_SECONDS))
            // P4-26: the owner's retention window has published bounds too (`MIN_OWNER_DAYS` /
            // `MAX_OWNER_DAYS`), and the slider draws inside them. Clipping here keeps a value
            // written by an older build or a restored backup from sitting outside the range the
            // screen offers — the one field this writer used to store as written.
            .putInt(
                KEY_RETENTION,
                settings.retentionDays.coerceIn(
                    com.shieldra.storage.EvidenceRetentionPolicy.MIN_OWNER_DAYS,
                    com.shieldra.storage.EvidenceRetentionPolicy.MAX_OWNER_DAYS,
                ),
            )
            .putBoolean(KEY_REMOTE, settings.remoteCommandsEnabled)
            .putBoolean(KEY_REMOTE_WIPE, settings.remoteWipeEnabled)
            .putBoolean(KEY_TRACK, settings.liveTrackingEnabled)
            .putInt(KEY_TRACK_INTERVAL, settings.trackingIntervalMinutes.coerceIn(TrackingCadence.MIN_INTERVAL_MINUTES, TrackingCadence.MAX_INTERVAL_MINUTES))
            .putInt(KEY_TRACK_DURATION, settings.trackingDurationMinutes.coerceIn(TrackingCadence.MIN_DURATION_MINUTES, TrackingCadence.MAX_DURATION_MINUTES))
            .putBoolean(KEY_DUAL_CAM, settings.dualCameraEnabled)
            .putBoolean(KEY_AUDIO, settings.audioEnabled)
            .putBoolean(KEY_MOTION_ENABLED, settings.motionEnabled)
            .putInt(KEY_AUDIO_SECONDS, settings.audioSeconds.coerceIn(AudioCapture.MIN_SECONDS, AudioCapture.MAX_SECONDS))
            .putBoolean(KEY_ESCALATION, settings.escalationEnabled)
            .putInt(KEY_ESCALATION_THRESHOLD, settings.escalationThreshold.coerceIn(EscalationPolicy.MIN_THRESHOLD, EscalationPolicy.MAX_THRESHOLD))
            .putBoolean(KEY_GEOFENCE, settings.geofenceEnabled)
            .putInt(KEY_GEOFENCE_INTERVAL, settings.geofenceIntervalMinutes.coerceIn(1, 60))
            .putBoolean(KEY_SNATCH_LOCK, settings.snatchLockEnabled)
            .putInt(
                KEY_SNATCH_INTERVAL,
                settings.snatchIntervalMinutes.coerceIn(
                    SnatchPolicy.MIN_INTERVAL_MINUTES,
                    SnatchPolicy.MAX_INTERVAL_MINUTES,
                ),
            )
            .putBoolean(KEY_SNATCH_SOUND, settings.snatchSoundEnabled)
            .putString(KEY_SNATCH_LOCK_MODE, settings.snatchLockMode.name)
            .putString(KEY_OWNER_CONTACT, settings.ownerContact.trim())
            .putString(KEY_LOST_MESSAGE, settings.lostMessage.trim())
            .apply()
    }

    /**
     * The plan is written only here, never by [save]: a settings screen holding an older snapshot must not
     * overwrite what Google Play last said (A-40).
     */
    fun setTier(tier: com.shieldra.billing.Tier) {
        prefs.edit().putString(KEY_TIER, tier.name).apply()
    }

    fun setArmed(armed: Boolean) {
        prefs.edit().putBoolean(KEY_ARMED, armed).apply()
    }

    /** When a protection guard last really ran a check (A-38); 0 means never. */
    fun lastCheckEpochMs(): Long = prefs.getLong(KEY_LAST_CHECK, 0L)

    fun markCheck(nowMs: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_LAST_CHECK, nowMs).apply()
    }

    /**
     * When a guard silence was last reported to the owner (audit development أ); 0 means never. Kept
     * beside the heartbeat it is judged against because the two are one question: this spell of silence
     * was reported, or it was not.
     */
    fun guardSilenceReportedAt(): Long = prefs.getLong(KEY_GUARD_SILENCE_REPORTED, 0L)

    fun setGuardSilenceReportedAt(nowMs: Long) {
        prefs.edit().putLong(KEY_GUARD_SILENCE_REPORTED, nowMs).apply()
    }

    /** The owner's safe zones (A-36); leaving them all while armed alerts. */
    fun safeZones(): List<SafeZone> =
        prefs.getStringSet(KEY_SAFE_ZONES, emptySet()).orEmpty().mapNotNull(::decodeZone)
            .sortedBy { it.name }

    fun setSafeZones(zones: List<SafeZone>) {
        prefs.edit().putStringSet(KEY_SAFE_ZONES, zones.map(::encodeZone).toSet()).apply()
    }

    private fun encodeZone(z: SafeZone): String =
        listOf(z.name.replace('\u0001', ' '), z.zone.latitude, z.zone.longitude, z.zone.radiusMeters)
            .joinToString("\u0001")

    private fun decodeZone(raw: String): SafeZone? {
        val p = raw.split('\u0001')
        if (p.size != 4) return null
        val lat = p[1].toDoubleOrNull() ?: return null
        val lon = p[2].toDoubleOrNull() ?: return null
        val rad = p[3].toDoubleOrNull() ?: return null
        return SafeZone(p[0], GeofenceLogic.Zone(lat, lon, rad))
    }

    /** The SIM identities present when protection was armed; the SIM guard compares against these. */
    fun simBaseline(): Set<String> = prefs.getStringSet(KEY_SIM_BASELINE, emptySet()).orEmpty()

    /**
     * Whether an armed baseline was ever stored. The distinction matters because an *empty* baseline is
     * an answer, not an absence: "no card was in this phone when protection armed" means a SIM that
     * appears later is a foreign one, which is exactly what a thief adds to get data on a stolen phone.
     * Installs from before the flag existed already hold a non-empty baseline, so they read as armed.
     */
    fun hasSimBaseline(): Boolean =
        prefs.getBoolean(KEY_SIM_BASELINE_RECORDED, false) || simBaseline().isNotEmpty()

    fun setSimBaseline(ids: Set<String>) {
        prefs.edit()
            .putStringSet(KEY_SIM_BASELINE, ids)
            .putBoolean(KEY_SIM_BASELINE_RECORDED, true)
            .apply()
    }

    /** The current countdown deadline, or null if no cycle is scheduled. */
    fun countdownDeadline(): CountdownDeadline? {
        if (!prefs.contains(KEY_CD_EPOCH)) return null
        return CountdownDeadline(
            epochDeadlineMs = prefs.getLong(KEY_CD_EPOCH, 0L),
            elapsedDeadlineMs = prefs.getLong(KEY_CD_ELAPSED, 0L),
        )
    }

    fun setCountdownDeadline(deadline: CountdownDeadline?) {
        val editor = prefs.edit()
        if (deadline == null) {
            editor.remove(KEY_CD_EPOCH).remove(KEY_CD_ELAPSED)
        } else {
            editor.putLong(KEY_CD_EPOCH, deadline.epochDeadlineMs).putLong(KEY_CD_ELAPSED, deadline.elapsedDeadlineMs)
        }
        editor.apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "shieldra_protection"
        const val KEY_ARMED = "armed"
        const val KEY_LOCK = "lock_enabled"
        const val KEY_SIM = "sim_enabled"
        const val KEY_BATTERY = "battery_enabled"
        const val KEY_LOCK_THRESHOLD = "lock_threshold"
        const val KEY_BATTERY_THRESHOLD = "battery_threshold"
        const val KEY_COUNTDOWN = "countdown_enabled"
        const val KEY_COUNTDOWN_INTERVAL = "countdown_interval_ms"
        const val KEY_MOTION_RESPONSE = "motion_response"
        const val KEY_MOTION_GRACE = "motion_grace_seconds"
        const val KEY_RETENTION = "retention_days"
        const val KEY_REMOTE = "remote_commands_enabled"

    /** P2-3: the erase switch, stored apart from the remote-control one so neither implies the other. */
    const val KEY_REMOTE_WIPE = "remote_wipe_enabled"
        const val KEY_TRACK = "live_tracking_enabled"
        const val KEY_TRACK_INTERVAL = "tracking_interval_minutes"
        const val KEY_TRACK_DURATION = "tracking_duration_minutes"
        const val KEY_DUAL_CAM = "dual_camera_enabled"
        const val KEY_AUDIO = "audio_enabled"
        const val KEY_MOTION_ENABLED = "motion_enabled"
        const val KEY_AUDIO_SECONDS = "audio_seconds"
        const val KEY_ESCALATION = "escalation_enabled"
        const val KEY_ESCALATION_THRESHOLD = "escalation_threshold"
        const val KEY_GEOFENCE = "geofence_enabled"
        const val KEY_GEOFENCE_INTERVAL = "geofence_interval_minutes"
        const val KEY_SNATCH_LOCK = "snatch_lock_enabled"
        const val KEY_SNATCH_INTERVAL = "snatch_interval_minutes"
        const val KEY_SNATCH_SOUND = "snatch_sound_enabled"
        const val KEY_SNATCH_LOCK_MODE = "snatch_lock_mode"
        const val KEY_SAFE_ZONES = "safe_zones"
        const val KEY_LAST_CHECK = "last_check_epoch_ms"
        const val KEY_GUARD_SILENCE_REPORTED = "guard_silence_reported_at"
        const val KEY_OWNER_CONTACT = "owner_contact"
        const val KEY_LOST_MESSAGE = "lost_message"
        const val KEY_TIER = "tier"
        const val KEY_SIM_BASELINE = "sim_baseline"
        const val KEY_SIM_BASELINE_RECORDED = "sim_baseline_recorded"
        const val KEY_CD_EPOCH = "countdown_epoch_deadline"
        const val KEY_CD_ELAPSED = "countdown_elapsed_deadline"
    }
}
