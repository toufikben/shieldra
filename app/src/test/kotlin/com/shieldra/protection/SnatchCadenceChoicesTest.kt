package com.shieldra.protection

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Owner decision 2026-12-03: the five- and ten-minute choices are not enough. The same list feeds
 * the settings chips, the proof window and the escalating cadence, so a new choice cannot mean one
 * thing on the screen and another in the ladder.
 *
 * The old ceiling (ten) also silently rewrote anything above it, which would have made a stored
 * fifteen look like ten after one Save. Every offered value now has to survive both reads.
 */
class SnatchCadenceChoicesTest {

    @Test
    fun `the owner can choose five to thirty minutes in five-minute steps`() {
        assertEquals(listOf(5, 10, 15, 20, 25, 30), SnatchPolicy.CHOICES_MINUTES)
        assertEquals(5, SnatchPolicy.MIN_INTERVAL_MINUTES)
        assertEquals(30, SnatchPolicy.MAX_INTERVAL_MINUTES)
    }

    @Test
    fun `every new choice is both the proof window and the evidence cadence`() {
        listOf(15, 20, 25, 30).forEach { minutes ->
            assertEquals(minutes * 60_000L, SnatchPolicy.proofWindowMs(minutes, 80, charging = false))
            assertEquals(minutes * 60_000L, SnatchPolicy.intervalMs(minutes, 80, charging = false))
        }
    }

    @Test
    fun `a value above the last choice is clipped to thirty minutes`() {
        assertEquals(30 * 60_000L, SnatchPolicy.proofWindowMs(60, null, charging = false))
        assertEquals(30 * 60_000L, SnatchPolicy.intervalMs(60, null, charging = false))
    }

    @Test
    fun `the battery floor still takes the longest step now that it is thirty`() {
        assertEquals(30 * 60_000L, SnatchPolicy.intervalMs(15, 5, charging = false))
        assertEquals(15 * 60_000L, SnatchPolicy.intervalMs(15, 5, charging = true))
    }
}
