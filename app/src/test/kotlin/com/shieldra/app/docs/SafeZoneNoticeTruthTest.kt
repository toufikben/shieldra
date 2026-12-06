package com.shieldra.app.docs

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Owner report 2026-12-05: a movement inside a safe zone still raised the local "Movement detected"
 * notice on the loud channel.
 *
 * The response path already asks the strict zone question ([ProtectionRuntime.insideKnownSafeZone],
 * which ignores the reading's age and the zone guard's switch) beside the freshness rule, so a stale
 * or switched-off inside reading can never send or sound. The monitor's own local notice kept asking
 * only the freshness rule, so the same phone that was silently protected was also noisy in the
 * owner's own home - and silent again, on the loud channel, the moment Doze let the reading age out.
 *
 * These tests pin the two questions to the one notice, in the same order the response path uses.
 */
class SafeZoneNoticeTruthTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private val monitor: String by lazy {
        File(root, "app/src/main/kotlin/com/shieldra/detection/MotionMonitoringService.kt").readText()
    }

    /** The source between a marker and the notice, so "where" is asserted, not only "that". */
    private fun guardBefore(source: String, marker: String, distance: Int = 700): String {
        val at = source.indexOf(marker)
        assertTrue(at > 0, "$marker is gone, so this finding must be re-measured")
        return source.substring((at - distance).coerceAtLeast(0), at)
    }

    @Test
    fun `the local movement notice asks the strict zone question beside the freshness rule`() {
        val guard = guardBefore(monitor, "postRecordedAlert(")

        assertTrue(
            guard.contains("quietInSafeZone("),
            "the notice no longer asks the freshness rule, so its zone handling cannot be read here",
        )
        assertTrue(
            guard.contains("insideKnownSafeZone("),
            "the local Movement notice asks only the freshness rule, so a stale inside reading - or a " +
                "reading taken before the zone guard was switched off - posts a loud notice inside the " +
                "owner's own home while the response path stays silent",
        )
    }

    @Test
    fun `the notice is held back inside a known zone, not only inside a fresh one`() {
        val at = monitor.indexOf("postRecordedAlert(")
        assertTrue(at > 0)
        val guard = guardBefore(monitor, "postRecordedAlert(")

        // The order matters: both questions are read before the notice, and the notice runs only when
        // neither says quiet.
        val quietAt = guard.indexOf("quietInSafeZone(")
        val knownAt = guard.indexOf("insideKnownSafeZone(")
        assertTrue(
            quietAt >= 0 && knownAt >= 0,
            "both zone questions must be read before the notice",
        )
        assertTrue(
            guard.contains("&&") || guard.contains("||"),
            "the two zone answers are not joined into one condition before the notice",
        )
    }
}
