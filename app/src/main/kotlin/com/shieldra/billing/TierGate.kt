package com.shieldra.billing

/** The owner's plan. FREE is the basic protection; PREMIUM unlocks every guard and channel. */
enum class Tier { FREE, PREMIUM }

/**
 * What each plan may use (owner decision, 2026-12-05: the free plan keeps the location **and** the
 * front-camera photo - a pin with no face is half the evidence - while everything else stays Pro).
 * The free plan: location by email plus the front-camera photo. The paid plan: the back camera,
 * audio, Telegram, the countdown, live tracking and remote commands. Pure, so the split is
 * unit-tested and every enforcement point asks the same question.
 */
object TierGate {
    fun allowsPhoto(tier: Tier): Boolean = true
    fun allowsBackCamera(tier: Tier): Boolean = tier == Tier.PREMIUM
    fun allowsAudio(tier: Tier): Boolean = tier == Tier.PREMIUM
    fun allowsTelegram(tier: Tier): Boolean = tier == Tier.PREMIUM
    fun allowsCountdown(tier: Tier): Boolean = tier == Tier.PREMIUM

    /** P2-12 (owner decision 2026-12-09): table mode is sold as Pro, so the gate is real, not copy. */
    fun allowsTableMode(tier: Tier): Boolean = tier == Tier.PREMIUM
    fun allowsTracking(tier: Tier): Boolean = tier == Tier.PREMIUM
    fun allowsRemote(tier: Tier): Boolean = tier == Tier.PREMIUM

    /**
     * P2-3: the remote wipe is the one power that cannot be undone, so it is gated on its own rather
     * than riding on `allowsRemote`. Keeping them separate means a future plan that includes remote
     * control but not the erase cannot be expressed by accident.
     */
    fun allowsRemoteWipe(tier: Tier): Boolean = tier == Tier.PREMIUM
}
