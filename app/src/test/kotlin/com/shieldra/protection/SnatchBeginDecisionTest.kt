package com.shieldra.protection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The decision to treat a confirmed Motion as a snatch is three-valued, not a boolean.
 *
 * `NOT_APPLICABLE` is the owner's own choice: the guard is off, or the phone is inside a place the
 * owner marked safe. The ordinary Motion response then runs exactly as before.
 *
 * `REFUSED` is a phone that wanted to challenge but cannot: no secure lock to prove ownership with,
 * or no permission to close the screen. That must never fall through to the ordinary response,
 * because the ordinary response sends the alert at once — the very thing the proof window exists to
 * prevent. The phone records the event and stays quiet.
 */
class SnatchBeginDecisionTest {

    @Test
    fun `a capable phone outside a safe zone owns the snatch`() {
        assertEquals(
            SnatchPolicy.BeginOutcome.OWNED,
            SnatchPolicy.beginOutcome(
                armed = true,
                snatchLockEnabled = true,
                insideSafeZone = false,
                secureLock = true,
            ),
        )
    }

    @Test
    fun `the owner switching the guard off leaves the ordinary response alone`() {
        assertEquals(
            SnatchPolicy.BeginOutcome.NOT_APPLICABLE,
            SnatchPolicy.beginOutcome(
                armed = true,
                snatchLockEnabled = false,
                insideSafeZone = false,
                secureLock = true,
            ),
        )
        assertEquals(
            SnatchPolicy.BeginOutcome.NOT_APPLICABLE,
            SnatchPolicy.beginOutcome(
                armed = false,
                snatchLockEnabled = true,
                insideSafeZone = false,
                secureLock = true,
            ),
        )
    }

    @Test
    fun `inside a known safe zone the phone is never locked`() {
        assertEquals(
            SnatchPolicy.BeginOutcome.NOT_APPLICABLE,
            SnatchPolicy.beginOutcome(
                armed = true,
                snatchLockEnabled = true,
                insideSafeZone = true,
                secureLock = true,
            ),
        )
    }

    @Test
    fun `a phone without a secure lock refuses instead of sending`() {
        assertEquals(
            SnatchPolicy.BeginOutcome.REFUSED,
            SnatchPolicy.beginOutcome(
                armed = true,
                snatchLockEnabled = true,
                insideSafeZone = false,
                secureLock = false,
            ),
        )
    }

    @Test
    fun `a stale inside reading still blocks the lock, whatever the zone guard says`() {
        // The snatch question is deliberately stricter than the quiet question: it drops freshness
        // and the zone-guard switch from the inputs. A reading that says "inside" is enough to keep
        // the phone unlocked; only a reading that says "outside", or no zone at all, allows the lock.
        assertTrue(SafeZoneQuietPolicy.blocksSnatch(hasZones = true, readingInside = true))
        assertFalse(SafeZoneQuietPolicy.blocksSnatch(hasZones = true, readingInside = false))
        assertFalse(SafeZoneQuietPolicy.blocksSnatch(hasZones = false, readingInside = true))
    }
}
