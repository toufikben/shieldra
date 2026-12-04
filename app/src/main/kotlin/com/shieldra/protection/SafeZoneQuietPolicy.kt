package com.shieldra.protection

/**
 * Whether the phone should stay discreet right now (owner decision 2026-11-08, restoring the safe-zone
 * quieting that design B had removed — but only the noisy layer, never the evidence).
 *
 * Inside a place the owner marked safe (home, work) the loud and periodic layer is nuisance: the
 * siren, the countdown signal and the Motion alert. Those go quiet. Detection and evidence do not:
 * a Motion still records its event and stores its photo/fix, and the wrong-unlock, SIM and battery
 * alerts are never touched by this policy — they are evidence, not noise. (The snatch lock is not
 * silenced here: A-47 makes it open only *outside* a zone, so inside one there is nothing to silence.)
 *
 * Fail-closed by construction: quiet needs the zone guard on, at least one zone to be inside of, a
 * reading that is still fresh, and that reading saying inside. No reading, a stale one, a clock that
 * jumped, no zones left, or being outside all mean full strength — so a thief cannot silence the phone
 * by holding an old reading, and a removed zone cannot keep the phone quiet by accident.
 *
 * Pure and Android-free so the rule that decides discretion is testable on the JVM.
 */
object SafeZoneQuietPolicy {

    fun isQuiet(
        geofenceEnabled: Boolean,
        hasZones: Boolean,
        readingFresh: Boolean,
        inside: Boolean,
    ): Boolean = geofenceEnabled && hasZones && readingFresh && inside

    /**
     * The stricter question the snatch guard asks (owner decision 2026-12-03): may this phone be
     * locked? A reading that says "inside a zone I still know" is enough to answer no, even when the
     * reading is older than the quiet rule trusts or the zone guard was switched off after it was
     * taken. The owner would rather miss a lock at home than have a thief's grab lock the phone in
     * the owner's own hands; and an aged reading is not evidence of being outside.
     *
     * No zones, or a reading that says outside, allows the lock. Pure, so both sides are stated.
     */
    fun blocksSnatch(hasZones: Boolean, readingInside: Boolean): Boolean =
        hasZones && readingInside
}
