package com.shieldra.app.presentation.screen.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shieldra.app.R
import com.shieldra.app.design.components.foundation.ShieldraButtonVariant
import com.shieldra.app.design.components.foundation.ShieldraChip
import com.shieldra.app.design.components.foundation.ShieldraFullWidthButton
import com.shieldra.app.design.components.foundation.ShieldraSlider
import com.shieldra.app.design.components.foundation.ShieldraSwitch
import com.shieldra.app.design.theme.ShieldraTheme
import com.shieldra.app.presentation.guard.SimGuardTruth
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.shieldra.app.design.components.foundation.ShieldraTextField
import com.shieldra.app.presentation.guard.MotionMonitoringPresentation
import com.shieldra.protection.AudioCapture
import com.shieldra.protection.BatteryBreathLogic
import com.shieldra.protection.CountdownDeadline
import com.shieldra.protection.EscalationPolicy
import com.shieldra.protection.FailedUnlockCounter
import com.shieldra.protection.MotionResponsePlan
import com.shieldra.protection.ProtectionSettings
import com.shieldra.protection.SnatchPolicy
import com.shieldra.protection.TrackingCadence
import com.shieldra.runtime.MonitoringClaim
import com.shieldra.storage.EvidenceRetentionPolicy

/** The permissions and consents a guard needs, read live from the platform. */
data class ProtectionPermissions(
    val camera: Boolean = false,
    val location: Boolean = false,
    val phone: Boolean = false,
    val notifications: Boolean = false,
    /**
     * The device-admin role. It is requested with watch-login and force-lock, so it lets Android
     * report a wrong unlock attempt and lets a confirmed snatch close the screen — and nothing else
     * (Lock Guard, A-46).
     */
    val deviceAdmin: Boolean = false,
    /**
     * Whether that role really holds the force-lock policy. An administrator granted before A-46 does
     * not silently gain it: Android keeps the policies it was granted with, so the owner has to switch
     * the role off and on once. False while [deviceAdmin] is true is exactly that case.
     */
    val lockPower: Boolean = false,
    /** Battery-optimization exemption, so the system does not doze the guards (A-33). */
    val batteryExemption: Boolean = false,
    /** Exact-alarm access, so the countdown fires on the second instead of "within the hour" (A-33). */
    val exactAlarms: Boolean = false,
    /**
     * Microphone, for the optional audio clip. Without it `AudioCapture.record` returns null, so the
     * Pro switch that pays for the clip would otherwise have no way to ever produce one.
     */
    val microphone: Boolean = false,
)

/**
 * The one screen the owner arms protection from and tunes the guards on (A-33/A-34). It states what
 * each guard will do, shows which permissions are still needed with a one-tap grant, and never
 * pretends a guard is working when its permission is missing. Arming is the explicit owner action
 * that lets the camera and location work in the background afterwards.
 */
@Composable
fun ProtectionSetupScreen(
    armed: Boolean,
    permissions: ProtectionPermissions,
    settings: ProtectionSettings,
    onGrantCamera: () -> Unit,
    onGrantLocation: () -> Unit,
    onGrantPhone: () -> Unit,
    onGrantNotifications: () -> Unit,
    onEnableDeviceAdmin: () -> Unit,
    onKeepAwake: () -> Unit,
    onGrantExactAlarms: () -> Unit,
    /**
     * Asks for the microphone. It sits in the checklist rather than beside the audio switch because
     * the switch is Pro-gated and the permission is not: an owner on the free plan still has to be
     * able to answer the prompt before upgrading, and a granted permission is what makes the switch
     * honest once they do.
     */
    onGrantMicrophone: () -> Unit = {},
    /**
     * Opens the vendor battery-manager guide. The exemption above is the only one of those switches an
     * Intent can reach, so the rest have to be flipped by hand (audit development ب).
     */
    onOpenSurvivalGuide: () -> Unit = {},
    /**
     * Arm or disarm. The current draft travels with the press: the switches on screen are what the
     * owner is arming, so the runtime stores them before it starts the guards (owner report
     * 2026-11-08 — a Motion switch flipped here and an Arm below it is one instruction).
     */
    onArmToggle: (ProtectionSettings) -> Unit,
    onSave: (ProtectionSettings) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** True only for copies not installed from Google Play (see the plan switch below). */
    planSwitchAllowed: Boolean = false,
    onTierChange: (com.shieldra.billing.Tier) -> Unit = {},
    /** Opens the Pro screen; a feature the free plan lacks sends the owner there. */
    onOpenPro: () -> Unit = {},
    /**
     * What the Motion service itself reports. A guard that is on but not monitoring is stated here,
     * with the one step that fixes it, instead of living only in the log (owner report 2026-11-08).
     */
    motionClaim: MonitoringClaim = MonitoringClaim.NoExecution,
    onStartMotion: () -> Unit = {},
    /**
     * True while a snatch is open on this phone (A-46). The screen then shows the owner the one action
     * that closes it — the in-app proof, beside the lock-screen demand and the credential itself.
     */
    snatchActive: Boolean = false,
    onConfirmOwner: () -> Unit = {},
    /**
     * Owner decision 2026-12-09: whether the wipe power is really held right now
     * ([DeviceRemoteWipePower.isGranted]). The switch below promises nothing by itself, so the
     * screen says so instead of letting the owner count on an erase the platform will refuse.
     */
    remoteWipeReady: Boolean = false,
) {
    val spacing = ShieldraTheme.spacing
    // G-8/G-9: saveable, so a language switch (which recreates the activity) keeps the draft, and no
    // longer keyed on `settings`, so arming from this screen's own top button stops wiping it.
    var draft by rememberSaveable { mutableStateOf(settings) }
    var openedWith by rememberSaveable { mutableStateOf(settings) }
    LaunchedEffect(settings) {
        val synced = draftAfterSettingsChange(draft, openedWith, settings)
        draft = synced.draft
        openedWith = synced.openedWith
    }
    var customMinutes by rememberSaveable {
        mutableStateOf(
            if (settings.countdownIntervalMs !in CountdownDeadline.PRESETS_MS) {
                (settings.countdownIntervalMs / 60_000L).toString()
            } else {
                ""
            },
        )
    }
    var customCountdownOpen by rememberSaveable { mutableStateOf(false) }
    // Owner report 2026-12-02: Save was lit on an untouched form, so a press re-stored an identical
    // record and the screen answered with silence — a button that cannot change anything, read as a
    // button that is broken. The draft's distance from the stored settings is the only fact that makes
    // a save meaningful, so it decides both buttons instead of being invisible.
    val dirty = draft != openedWith

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacing.l, vertical = spacing.l),
    ) {
        // P2-19 (owner decision 2026-12-09): a way back that is not buried at the form's end.
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.nav_back),
            )
        }
        // ===== Status + arm/disarm =====
        Text(
            text = stringResource(R.string.protection_title),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(spacing.xs))
        Text(
            text = stringResource(if (armed) R.string.protection_state_armed else R.string.protection_state_disarmed),
            style = MaterialTheme.typography.titleMedium,
            color = if (armed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(spacing.m))
        ShieldraFullWidthButton(
            text = stringResource(if (armed) R.string.protection_disarm else R.string.protection_arm),
            onClick = {
                onArmToggle(draft)
                // Arm stores this draft, so the form is no longer holding anything the record lacks.
                // Leaving it "unsaved" kept Save lit beside a change that was already in storage.
                openedWith = draft
            },
            variant = if (armed) ShieldraButtonVariant.Destructive else ShieldraButtonVariant.Primary,
            modifier = Modifier.fillMaxWidth(),
        )

        // ===== A snatch is open right now (A-46) =====
        // The owner who opened the app during the proof window must not have to find the stop
        // control inside the settings list: the incident, and the one press that ends it, come first.
        if (snatchActive) {
            Spacer(Modifier.height(spacing.m))
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(spacing.m)) {
                    Text(
                        text = stringResource(R.string.protection_snatch_active),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(spacing.s))
                    ShieldraFullWidthButton(
                        text = stringResource(R.string.protection_snatch_confirm),
                        onClick = onConfirmOwner,
                        variant = ShieldraButtonVariant.Destructive,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // ===== Plan (test switch) =====
        // The plan is Google Play's to decide (A-40). This manual switch exists only for copies that were
        // not installed from Play, so a sideloaded test build can try both plans; a Play build never shows it.
        if (planSwitchAllowed) {
            SectionTitle(stringResource(R.string.protection_plan_title))
            Text(
                text = stringResource(R.string.protection_plan_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(spacing.s))
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.s)) {
                ShieldraChip(
                    label = stringResource(R.string.protection_plan_free),
                    selected = draft.tier == com.shieldra.billing.Tier.FREE,
                    onClick = {
                        draft = draft.copy(tier = com.shieldra.billing.Tier.FREE)
                        onTierChange(com.shieldra.billing.Tier.FREE)
                    },
                )
                ShieldraChip(
                    label = stringResource(R.string.protection_plan_premium),
                    selected = draft.tier == com.shieldra.billing.Tier.PREMIUM,
                    onClick = {
                        draft = draft.copy(tier = com.shieldra.billing.Tier.PREMIUM)
                        onTierChange(com.shieldra.billing.Tier.PREMIUM)
                    },
                )
            }
        }

        // ===== Permissions checklist =====
        SectionTitle(stringResource(R.string.protection_permissions_title))
        PermissionRow(stringResource(R.string.protection_perm_camera), permissions.camera, onGrantCamera)
        // The audio clip is the one evidence type the checklist used to leave out: RECORD_AUDIO was in
        // the manifest and in AudioCapture's own guard, but nothing ever asked for it, so the Pro
        // switch recorded nothing for the life of the install.
        PermissionRow(stringResource(R.string.protection_perm_microphone), permissions.microphone, onGrantMicrophone)
        PermissionRow(stringResource(R.string.protection_perm_location), permissions.location, onGrantLocation)
        PermissionRow(stringResource(R.string.protection_perm_notifications), permissions.notifications, onGrantNotifications)
        // The Lock Guard cannot hear a wrong unlock attempt until this role is active; the toggle below
        // still saves, but the row keeps the missing capability visible instead of implied.
        PermissionRow(stringResource(R.string.protection_perm_device_admin), permissions.deviceAdmin, onEnableDeviceAdmin)
        // A-46: an administrator granted before force-lock exists does not gain it by update. The row
        // above already reads "granted", so without this line the owner would believe the screen can
        // close and only learn otherwise during a theft. Opening the same system screen lets them
        // switch the role off and on once.
        if (permissions.deviceAdmin && !permissions.lockPower) {
            SnatchLockRegrantRow(onFix = onEnableDeviceAdmin)
        }
        PermissionRow(stringResource(R.string.protection_perm_phone), permissions.phone, onGrantPhone)
        PermissionRow(stringResource(R.string.protection_perm_keep_awake), permissions.batteryExemption, onKeepAwake)
        // Exact scheduling is a special access the owner grants in system settings; until then the
        // countdown still fires, just less precisely (audit F-PLAY-1, A-33).
        PermissionRow(stringResource(R.string.protection_perm_exact_alarms), permissions.exactAlarms, onGrantExactAlarms)
        Spacer(Modifier.height(spacing.s))
        // The guards die on the vendor's battery manager long before any thief touches them, and no
        // Intent opens those menus: the screen states the paths and the owner follows them by hand.
        ShieldraFullWidthButton(
            text = stringResource(R.string.survival_guide_button),
            onClick = onOpenSurvivalGuide,
            variant = ShieldraButtonVariant.Secondary,
        )

        // ===== Guards =====
        SectionTitle(stringResource(R.string.protection_guards_title))
        GuardToggle(
            title = stringResource(R.string.protection_guard_lock),
            subtitle = stringResource(R.string.protection_guard_lock_desc),
            checked = draft.lockEnabled,
        ) { draft = draft.copy(lockEnabled = it) }
        if (draft.lockEnabled) {
            // 1..5 wrong attempts; the counter's own bounds are the slider's bounds, so the setting can
            // never ask for a count the counter would clamp silently.
            StepperRow(
                label = stringResource(R.string.protection_lock_threshold, draft.lockThreshold),
                value = draft.lockThreshold.toFloat(),
                range = FailedUnlockCounter.MIN_THRESHOLD.toFloat()..FailedUnlockCounter.MAX_THRESHOLD.toFloat(),
                steps = FailedUnlockCounter.MAX_THRESHOLD - FailedUnlockCounter.MIN_THRESHOLD - 1,
            ) { draft = draft.copy(lockThreshold = it.toInt()) }
        }
        GuardToggle(
            title = stringResource(R.string.protection_guard_sim),
            subtitle = stringResource(SimGuardTruth.descriptionRes),
            // P2-6: the embedded caveat sits under the switch, where the owner sets the guard, not in
            // a help page they would only reach after a false alarm.
            note = stringResource(SimGuardTruth.embeddedNoteRes),
            checked = draft.simEnabled,
        ) { draft = draft.copy(simEnabled = it) }
        GuardToggle(
            title = stringResource(R.string.protection_guard_battery),
            subtitle = stringResource(R.string.protection_guard_battery_desc),
            checked = draft.batteryEnabled,
        ) { draft = draft.copy(batteryEnabled = it) }
        if (draft.batteryEnabled) {
            // The guard's own bounds, not a literal: the screen used to draw 5..50 while
            // BatteryBreathLogic accepts from 3, so the two lowest levels it honours were unreachable.
            StepperRow(
                label = stringResource(R.string.protection_battery_level, draft.batteryThreshold),
                value = draft.batteryThreshold.toFloat(),
                range = BatteryBreathLogic.MIN_LEVEL.toFloat()..BatteryBreathLogic.MAX_LEVEL.toFloat(),
                steps = BatteryBreathLogic.MAX_LEVEL - BatteryBreathLogic.MIN_LEVEL - 1,
            ) { draft = draft.copy(batteryThreshold = it.toInt()) }
        }

        GuardToggle(
            title = stringResource(R.string.protection_motion_with_arming),
            subtitle = stringResource(R.string.protection_motion_with_arming_desc),
            checked = draft.motionEnabled,
        ) { draft = draft.copy(motionEnabled = it) }
        // While armed, an enabled Motion guard must show whether it is actually monitoring. Arming
        // cannot start it without the notification permission, and that refusal must not be silent.
        if (draft.motionEnabled && armed) {
            val motionStatus = MotionMonitoringPresentation.setupStatus(motionClaim, permissions.notifications)
            MotionStatusRow(
                status = motionStatus,
                onGrant = onGrantNotifications,
                onStart = onStartMotion,
            )
        }
        // A-46: what a confirmed Motion becomes outside a safe zone. On by default beside the guard,
        // and the six chips are the owner's only cadence choices; SnatchPolicy clamps anything else.
        GuardToggle(
            title = stringResource(R.string.protection_snatch_lock),
            subtitle = stringResource(R.string.protection_snatch_lock_desc),
            checked = draft.snatchLockEnabled,
        ) { draft = draft.copy(snatchLockEnabled = it) }
        if (draft.snatchLockEnabled) {
            // Owner decision 2026-12-12: strict opens the lock only on the measured gesture;
            // standard keeps the lock on the confirmation itself. The choice changes the lock
            // only — recording and the response plan stay the same either way.
            Text(
                text = stringResource(R.string.protection_snatch_mode),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(spacing.xs))
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.s),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                ShieldraChip(
                    label = stringResource(R.string.protection_snatch_mode_strict),
                    selected = draft.snatchLockMode == ProtectionSettings.SnatchLockMode.STRICT_SIGNATURE,
                    onClick = {
                        draft = draft.copy(
                            snatchLockMode = ProtectionSettings.SnatchLockMode.STRICT_SIGNATURE,
                        )
                    },
                )
                ShieldraChip(
                    label = stringResource(R.string.protection_snatch_mode_standard),
                    selected = draft.snatchLockMode == ProtectionSettings.SnatchLockMode.CONFIRMED_MOTION,
                    onClick = {
                        draft = draft.copy(
                            snatchLockMode = ProtectionSettings.SnatchLockMode.CONFIRMED_MOTION,
                        )
                    },
                )
            }
            Spacer(Modifier.height(spacing.xs))
            Text(
                text = stringResource(
                    if (draft.snatchLockMode == ProtectionSettings.SnatchLockMode.STRICT_SIGNATURE) {
                        R.string.protection_snatch_mode_strict_desc
                    } else {
                        R.string.protection_snatch_mode_standard_desc
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(spacing.xs))
            Text(
                text = stringResource(R.string.protection_snatch_interval),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(spacing.xs))
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.s),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                SnatchPolicy.CHOICES_MINUTES.forEach { minutes ->
                    ShieldraChip(
                        label = stringResource(R.string.protection_snatch_interval_value, minutes),
                        selected = draft.snatchIntervalMinutes == minutes,
                        onClick = { draft = draft.copy(snatchIntervalMinutes = minutes) },
                    )
                }
            }
            Spacer(Modifier.height(spacing.xs))
            Text(
                text = stringResource(R.string.protection_snatch_battery_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Owner decision 2026-12-03: the siren is a choice and off by default; vibration and the
            // lock-screen notice carry the challenge either way.
            GuardToggle(
                title = stringResource(R.string.protection_snatch_sound),
                subtitle = stringResource(R.string.protection_snatch_sound_desc),
                checked = draft.snatchSoundEnabled,
            ) { draft = draft.copy(snatchSoundEnabled = it) }
        }

        // ===== Evidence (dual camera + audio) =====
        SectionTitle(stringResource(R.string.protection_evidence_title))
        GuardToggle(
            title = stringResource(R.string.protection_dual_camera),
            subtitle = stringResource(R.string.protection_dual_camera_desc),
            checked = draft.dualCameraEnabled && com.shieldra.billing.TierGate.allowsBackCamera(draft.tier),
            locked = !com.shieldra.billing.TierGate.allowsBackCamera(draft.tier),
            onLocked = onOpenPro,
        ) { draft = draft.copy(dualCameraEnabled = it) }
        GuardToggle(
            title = stringResource(R.string.protection_audio),
            subtitle = stringResource(R.string.protection_audio_desc),
            // The switch can be on while the clip is impossible: the recorder refuses without the
            // microphone. Saying so under the switch is the only place the owner would look.
            note = if (draft.audioEnabled && !permissions.microphone) {
                stringResource(R.string.protection_audio_needs_microphone)
            } else {
                null
            },
            checked = draft.audioEnabled && com.shieldra.billing.TierGate.allowsAudio(draft.tier),
            locked = !com.shieldra.billing.TierGate.allowsAudio(draft.tier),
            onLocked = onOpenPro,
        ) { draft = draft.copy(audioEnabled = it) }
        if (draft.audioEnabled) {
            // The recorder's own bounds: it used to be 5..30 in the screen while AudioCapture clamped
            // to 3..60, so the slider offered a promise the recorder never made in either direction.
            StepperRow(
                label = stringResource(R.string.protection_audio_seconds, draft.audioSeconds),
                value = draft.audioSeconds.toFloat(),
                range = AudioCapture.MIN_SECONDS.toFloat()..AudioCapture.MAX_SECONDS.toFloat(),
                steps = AudioCapture.MAX_SECONDS - AudioCapture.MIN_SECONDS - 1,
            ) { draft = draft.copy(audioSeconds = it.toInt()) }
        }

        // ===== Table mode (motion response) =====
        SectionTitle(
            stringResource(R.string.protection_motion_title) +
                if (!com.shieldra.billing.TierGate.allowsTableMode(draft.tier)) {
                    " · " + stringResource(R.string.pro_pill)
                } else {
                    ""
                },
        )
        Text(
            text = stringResource(R.string.protection_motion_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(spacing.s))
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(spacing.s)) {
            ShieldraChip(
                label = stringResource(R.string.protection_motion_silent),
                selected = draft.motionResponse == ProtectionSettings.MotionResponse.SILENT,
                onClick = {
                    if (com.shieldra.billing.TierGate.allowsTableMode(draft.tier)) {
                        draft = draft.copy(motionResponse = ProtectionSettings.MotionResponse.SILENT)
                    } else {
                        onOpenPro()
                    }
                },
            )
            ShieldraChip(
                label = stringResource(R.string.protection_motion_siren),
                selected = draft.motionResponse == ProtectionSettings.MotionResponse.SIREN,
                onClick = {
                    if (com.shieldra.billing.TierGate.allowsTableMode(draft.tier)) {
                        draft = draft.copy(motionResponse = ProtectionSettings.MotionResponse.SIREN)
                    } else {
                        onOpenPro()
                    }
                },
            )
            ShieldraChip(
                label = stringResource(R.string.protection_motion_grace),
                selected = draft.motionResponse == ProtectionSettings.MotionResponse.GRACE_THEN_SIREN,
                onClick = {
                    if (com.shieldra.billing.TierGate.allowsTableMode(draft.tier)) {
                        draft = draft.copy(motionResponse = ProtectionSettings.MotionResponse.GRACE_THEN_SIREN)
                    } else {
                        onOpenPro()
                    }
                },
            )
        }
        if (draft.motionResponse == ProtectionSettings.MotionResponse.GRACE_THEN_SIREN) {
            Spacer(Modifier.height(spacing.s))
            // The plan's own bounds: the responder accepts any non-negative wait, so 3..30 was a
            // number the screen invented and nothing else published.
            StepperRow(
                label = stringResource(R.string.protection_motion_grace_seconds, draft.motionGraceSeconds),
                value = draft.motionGraceSeconds.toFloat(),
                range = MotionResponsePlan.MIN_GRACE_SECONDS.toFloat()..MotionResponsePlan.MAX_GRACE_SECONDS.toFloat(),
                steps = MotionResponsePlan.MAX_GRACE_SECONDS - MotionResponsePlan.MIN_GRACE_SECONDS - 1,
            ) { value ->
                if (com.shieldra.billing.TierGate.allowsTableMode(draft.tier)) {
                    draft = draft.copy(motionGraceSeconds = value.toInt())
                } else {
                    onOpenPro()
                }
            }
        }

        // ===== Escalation siren =====
        // The policy and the service have always honoured these two fields (a burst of confirmed
        // intrusions inside ten minutes sounds the siren), but no screen ever drew them and no string
        // named them, so the owner could not switch the siren on at all. The stepper takes its range
        // from EscalationPolicy so the number shown is the number the store accepts.
        SectionTitle(stringResource(R.string.protection_escalation_title))
        GuardToggle(
            title = stringResource(R.string.protection_escalation),
            subtitle = stringResource(R.string.protection_escalation_desc),
            checked = draft.escalationEnabled,
        ) { draft = draft.copy(escalationEnabled = it) }
        if (draft.escalationEnabled) {
            StepperRow(
                label = stringResource(R.string.protection_escalation_threshold, draft.escalationThreshold),
                value = draft.escalationThreshold.toFloat(),
                range = EscalationPolicy.MIN_THRESHOLD.toFloat()..EscalationPolicy.MAX_THRESHOLD.toFloat(),
                steps = EscalationPolicy.MAX_THRESHOLD - EscalationPolicy.MIN_THRESHOLD - 1,
            ) { draft = draft.copy(escalationThreshold = it.toInt()) }
        }

        // ===== Countdown =====
        SectionTitle(stringResource(R.string.protection_countdown_title))
        GuardToggle(
            title = stringResource(R.string.protection_countdown_enable),
            subtitle = stringResource(R.string.protection_countdown_desc),
            checked = draft.countdownEnabled && com.shieldra.billing.TierGate.allowsCountdown(draft.tier),
            locked = !com.shieldra.billing.TierGate.allowsCountdown(draft.tier),
            onLocked = onOpenPro,
        ) { draft = draft.copy(countdownEnabled = it) }
        if (draft.countdownEnabled) {
            Spacer(Modifier.height(spacing.s))
            val isCustom = draft.countdownIntervalMs !in CountdownDeadline.PRESETS_MS
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.s),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                CountdownDeadline.PRESETS_MS.forEach { ms ->
                    CountdownPreset(draft, ms) { draft = it }
                }
                ShieldraChip(
                    label = stringResource(R.string.protection_countdown_custom),
                    selected = isCustom,
                    onClick = { customCountdownOpen = true },
                )
            }
            if (customCountdownOpen || isCustom) {
                Spacer(Modifier.height(spacing.xs))
                ShieldraTextField(
                    value = customMinutes,
                    onValueChange = { value ->
                        customMinutes = value.filter(Char::isDigit).take(5)
                        customMinutes.toLongOrNull()?.let { minutes ->
                            // Floor at the one-minute minimum the deadline enforces anyway.
                            draft = draft.copy(countdownIntervalMs = (minutes * 60_000L).coerceAtLeast(60_000L))
                        }
                    },
                    label = stringResource(R.string.protection_countdown_custom_minutes),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }

        // ===== Remote control (Telegram) =====
        SectionTitle(stringResource(R.string.protection_remote_title))
        GuardToggle(
            title = stringResource(R.string.protection_remote_enable),
            subtitle = stringResource(R.string.protection_remote_desc),
            checked = draft.remoteCommandsEnabled && com.shieldra.billing.TierGate.allowsRemote(draft.tier),
            locked = !com.shieldra.billing.TierGate.allowsRemote(draft.tier),
            onLocked = onOpenPro,
        ) { draft = draft.copy(remoteCommandsEnabled = it) }
        if (draft.remoteCommandsEnabled) {
            Text(
                text = stringResource(R.string.protection_remote_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(spacing.s))
            // P2-3 (owner decision 2026-11-27): the erase is its own switch, off by default, and it
            // never rides on the remote-control switch above. The subtitle states the double
            // confirmation in the owner's own words, because a warning he did not read is not a warning.
            GuardToggle(
                title = stringResource(R.string.protection_remote_wipe_enable),
                subtitle = stringResource(R.string.protection_remote_wipe_desc),
                checked = draft.remoteWipeEnabled && com.shieldra.billing.TierGate.allowsRemoteWipe(draft.tier),
                locked = !com.shieldra.billing.TierGate.allowsRemoteWipe(draft.tier),
                onLocked = onOpenPro,
            ) { draft = draft.copy(remoteWipeEnabled = it) }
            if (draft.remoteWipeEnabled) {
                Text(
                    text = stringResource(R.string.protection_remote_wipe_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(spacing.xs))
                // Owner decision 2026-12-09: the erase only exists while the platform grants the
                // wipe policy. This line is the live truth of that, so the switch never reads as
                // a promise the phone cannot keep.
                Text(
                    text = stringResource(
                        if (remoteWipeReady) {
                            R.string.protection_remote_wipe_ready
                        } else {
                            R.string.protection_remote_wipe_not_ready
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (remoteWipeReady) {
                        ShieldraTheme.semantic.protection
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
        }

        // ===== The owner's contact and lost message =====
        // A-46: these two fields feed two notices now — the Telegram /lost reply, and the lock-screen
        // demand a confirmed snatch leaves behind (SnatchDemand), where a stranger needs a way to reach
        // the owner. The contact is validated as a phone number or an address, never assumed usable.
        SectionTitle(stringResource(R.string.protection_notice_title))
        val contactKind = com.shieldra.protection.OwnerContact.kind(draft.ownerContact)
        val contactUnusable = draft.ownerContact.isNotBlank() &&
            contactKind == com.shieldra.protection.ContactKind.UNKNOWN
        ShieldraTextField(
            value = draft.ownerContact,
            onValueChange = { draft = draft.copy(ownerContact = it) },
            label = stringResource(R.string.protection_owner_contact),
        )
        Spacer(Modifier.height(spacing.xs))
        Text(
            text = stringResource(
                if (contactUnusable) R.string.protection_owner_contact_error
                else R.string.protection_owner_contact_hint,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = if (contactUnusable) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(spacing.s))
        ShieldraTextField(
            value = draft.lostMessage,
            onValueChange = { draft = draft.copy(lostMessage = it) },
            label = stringResource(R.string.protection_lost_message),
        )
        Spacer(Modifier.height(spacing.xs))
        Text(
            text = stringResource(R.string.protection_theft_notice_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        GuardToggle(
            title = stringResource(R.string.protection_track_enable),
            subtitle = stringResource(R.string.protection_track_desc),
            checked = draft.liveTrackingEnabled && com.shieldra.billing.TierGate.allowsTracking(draft.tier),
            locked = !com.shieldra.billing.TierGate.allowsTracking(draft.tier),
            onLocked = onOpenPro,
        ) { draft = draft.copy(liveTrackingEnabled = it) }
        if (draft.liveTrackingEnabled) {
            // The map tab prints these two numbers back to the owner, so they have to be his to set.
            // The ranges come from TrackingCadence, the same object that spaces the pings.
            StepperRow(
                label = stringResource(R.string.protection_track_interval, draft.trackingIntervalMinutes),
                value = draft.trackingIntervalMinutes.toFloat(),
                range = TrackingCadence.MIN_INTERVAL_MINUTES.toFloat()..TrackingCadence.MAX_INTERVAL_MINUTES.toFloat(),
                steps = TrackingCadence.MAX_INTERVAL_MINUTES - TrackingCadence.MIN_INTERVAL_MINUTES - 1,
            ) { draft = draft.copy(trackingIntervalMinutes = it.toInt()) }
            StepperRow(
                label = stringResource(R.string.protection_track_duration, draft.trackingDurationMinutes),
                value = draft.trackingDurationMinutes.toFloat(),
                range = TrackingCadence.MIN_DURATION_MINUTES.toFloat()..TrackingCadence.MAX_DURATION_MINUTES.toFloat(),
                steps = TrackingCadence.MAX_DURATION_MINUTES - TrackingCadence.MIN_DURATION_MINUTES - 1,
            ) { draft = draft.copy(trackingDurationMinutes = it.toInt()) }
        }

        // ===== Evidence retention =====
        // The window is read once, when storage opens, so this control cannot promise an effect inside
        // the running process: the subtitle says the change lands on the next start. The range comes
        // from EvidenceRetentionPolicy so the screen offers exactly what the sweeper honours.
        SectionTitle(stringResource(R.string.protection_retention))
        Text(
            text = stringResource(R.string.protection_retention_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StepperRow(
            label = stringResource(R.string.protection_retention_days, draft.retentionDays),
            value = draft.retentionDays.toFloat(),
            range = EvidenceRetentionPolicy.MIN_OWNER_DAYS.toFloat()..EvidenceRetentionPolicy.MAX_OWNER_DAYS.toFloat(),
            steps = EvidenceRetentionPolicy.MAX_OWNER_DAYS - EvidenceRetentionPolicy.MIN_OWNER_DAYS - 1,
        ) { draft = draft.copy(retentionDays = it.toInt()) }

        Spacer(Modifier.height(spacing.xl))
        // A press that cannot change anything is not offered as an edit control: while the draft
        // equals what is stored, Save and Cancel are visibly unavailable, and the line above says so
        // in words instead of leaving the owner to guess from a dimmed label (owner report 2026-12-02).
        if (dirty) {
            Text(
                text = stringResource(R.string.protection_unsaved_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(spacing.xs))
        }
        ShieldraFullWidthButton(
            text = stringResource(R.string.protection_save),
            onClick = {
                onSave(draft)
                // The host stores this draft, so it becomes the new baseline. Without this the form
                // still reported an unsaved change after a successful save and kept the same lit,
                // do-nothing button — the owner's "static Save" was partly this (2026-12-02).
                openedWith = draft
            },
            enabled = dirty,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(spacing.s))
        ShieldraFullWidthButton(
            text = stringResource(R.string.action_cancel),
            onClick = {
                // Cancel discards the edits rather than merely leaving: it returns the form to what
                // is stored, then goes back, so a re-entry cannot resurrect a draft the owner
                // dropped. It stays available on an untouched form on purpose — this screen has no
                // top back arrow, so gating it on `dirty` would leave no visible way out (owner
                // report 2026-12-02).
                draft = openedWith
                onBack()
            },
            variant = ShieldraButtonVariant.Ghost,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    val spacing = ShieldraTheme.spacing
    Spacer(Modifier.height(spacing.l))
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground,
        fontWeight = FontWeight.SemiBold,
    )
    Spacer(Modifier.height(spacing.s))
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    val spacing = ShieldraTheme.spacing
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(vertical = spacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (granted) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.wrapContentWidth().padding(end = spacing.s))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (!granted) {
                ShieldraChip(
                    label = stringResource(R.string.protection_grant),
                    selected = false,
                    onClick = onGrant,
                )
            }
        }
    }
}

@Composable
private fun GuardToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    locked: Boolean = false,
    note: String? = null,
    onLocked: () -> Unit = {},
    onChange: (Boolean) -> Unit,
) {
    val spacing = ShieldraTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (locked) Modifier.clickable(onClick = onLocked) else Modifier)
            .padding(vertical = spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = if (locked) "$title  ·  ${stringResource(R.string.pro_pill)}" else title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // A caveat the owner must read before trusting the guard: shown whenever the guard is on,
            // because a limit read after the alarm is a limit that already cost them a false alarm.
            if (note != null && checked) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (locked) {
            ShieldraSwitch(checked = false, onCheckedChange = { onLocked() })
        } else {
            ShieldraSwitch(checked = checked, onCheckedChange = onChange)
        }
    }
}

/**
 * The live state of the Motion guard while protection is armed. It reports the service's own claim,
 * never the fact that the toggle is on; when monitoring is down it offers exactly one next step —
 * allow notifications, or start it now.
 */
@Composable
private fun MotionStatusRow(
    status: MotionMonitoringPresentation.SetupStatus,
    onGrant: () -> Unit,
    onStart: () -> Unit,
) {
    val spacing = ShieldraTheme.spacing
    val active = status == MotionMonitoringPresentation.SetupStatus.ACTIVE
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(vertical = spacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (active) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.wrapContentWidth().padding(end = spacing.s))
            Text(
                text = stringResource(MotionMonitoringPresentation.setupTextRes(status)),
                style = MaterialTheme.typography.bodySmall,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            when (status) {
                MotionMonitoringPresentation.SetupStatus.ACTIVE -> Unit
                MotionMonitoringPresentation.SetupStatus.NEEDS_NOTIFICATION_PERMISSION -> ShieldraChip(
                    label = stringResource(R.string.protection_grant),
                    selected = false,
                    onClick = onGrant,
                )
                MotionMonitoringPresentation.SetupStatus.NOT_STARTED -> ShieldraChip(
                    label = stringResource(R.string.protection_motion_start_now),
                    selected = false,
                    onClick = onStart,
                )
            }
        }
    }
}

/**
 * The one case the permission checklist cannot express: the admin role is active, but it was granted
 * before force-lock existed, so Android kept the old policy set. The fix is the owner switching the
 * role off and on once; the row says so and opens that same system screen.
 */
@Composable
private fun SnatchLockRegrantRow(onFix: () -> Unit) {
    val spacing = ShieldraTheme.spacing
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(vertical = spacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.RadioButtonUnchecked,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.wrapContentWidth().padding(end = spacing.s))
            Text(
                text = stringResource(R.string.protection_snatch_regrant),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            ShieldraChip(
                label = stringResource(R.string.protection_grant),
                selected = false,
                onClick = onFix,
            )
        }
    }
}

@Composable
private fun StepperRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit) {
    val spacing = ShieldraTheme.spacing
    Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ShieldraSlider(value = value, onValueChange = onChange, valueRange = range, steps = steps, modifier = Modifier.fillMaxWidth())
    Spacer(Modifier.height(spacing.xs))
}

@Composable
private fun CountdownPreset(draft: ProtectionSettings, intervalMs: Long, onPick: (ProtectionSettings) -> Unit) {
    ShieldraChip(
        label = countdownLabel(intervalMs),
        selected = draft.countdownIntervalMs == intervalMs,
        onClick = { onPick(draft.copy(countdownIntervalMs = intervalMs)) },
    )
}

@Composable
private fun countdownLabel(intervalMs: Long): String {
    val minutes = intervalMs / 60_000L
    return when {
        minutes < 60 -> stringResource(R.string.protection_countdown_minutes, minutes)
        minutes < 24 * 60 -> stringResource(R.string.protection_countdown_hours, minutes / 60)
        else -> stringResource(R.string.protection_countdown_days, minutes / (24 * 60))
    }
}
