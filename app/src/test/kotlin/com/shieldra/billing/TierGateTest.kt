package com.shieldra.billing

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The owner's free/paid split, corrected 2026-12-05: the free plan gets the **location and the
 * front-camera photo together**, because a pin with no face is half the evidence a stolen phone can
 * give. The back camera and the audio clip stay Pro.
 */
class TierGateTest {
    @Test
    fun the_free_plan_sends_the_location_and_the_front_photo() {
        val free = Tier.FREE
        assertTrue(TierGate.allowsEmail(free))
        assertTrue(TierGate.allowsLocation(free))
        assertTrue(
            TierGate.allowsPhoto(free),
            "the free plan no longer carries the front-camera photo, so a free owner receives a pin " +
                "with no face - the half of the evidence the owner asked for on 2026-12-05",
        )
        assertFalse(TierGate.allowsBackCamera(free))
        assertFalse(TierGate.allowsAudio(free))
        assertFalse(TierGate.allowsTelegram(free))
        assertFalse(TierGate.allowsCountdown(free))
        assertFalse(TierGate.allowsTracking(free))
        assertFalse(TierGate.allowsRemote(free))
    }

    @Test
    fun the_paid_plan_unlocks_everything() {
        val paid = Tier.PREMIUM
        listOf(
            TierGate.allowsEmail(paid), TierGate.allowsLocation(paid), TierGate.allowsPhoto(paid),
            TierGate.allowsBackCamera(paid), TierGate.allowsAudio(paid), TierGate.allowsTelegram(paid),
            TierGate.allowsCountdown(paid), TierGate.allowsTracking(paid), TierGate.allowsRemote(paid),
        ).forEach { assertTrue(it) }
    }
}
