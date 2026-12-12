package com.shieldra.app.docs

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner correction of 2026-12-04: a lift is not first sorted into "snatch" and "ordinary" while the
 * screen stays open. Every Motion the guard confirms is strong enough to be a grab, and the cheap
 * answer is the same one the challenge already gives: close the screen now, send nothing, and let the
 * owner prove the phone is theirs during the window they chose.
 *
 * 1. The measured signature can no longer decide whether the challenge opens. It used to: a confirmed
 *    lift without it took the ordinary response, which photographed, fixed and sent at once — the
 *    exact report the owner made.
 * 2. The challenge cannot wait for the signature's follow-up window either. A grab measured for three
 *    seconds and then held for six more while the classifier finishes is a screen still open in a
 *    thief's hand.
 * 3. A known safe zone still sends nothing, even when the quiet rule (freshness and its own switch)
 *    would not call the reading quiet. The strict zone question is the one that decides.
 *
 * Owner decision 2026-12-12 adds the strict mode beside it: there the measured gesture judges the
 * window before the challenge may open, an ordinary movement never opens it, and the same
 * confirmation opens it at once in the standard mode. The checks below keep measuring the standard
 * entry point exactly as before; the strict gate is asserted where the service keeps it.
 */
class MotionChallengeEveryLiftTruthTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private fun source(path: String): String =
        File(root, "app/src/main/kotlin/com/shieldra/$path").readText()

    private val responder: String by lazy { source("protection/TableModeResponder.kt") }
    private val coordinator: String by lazy { source("protection/SnatchCoordinator.kt") }
    private val service: String by lazy { source("detection/MotionMonitoringService.kt") }
    private val protection: String by lazy { source("protection/ProtectionService.kt") }

    /** The body of one function, from its signature to the next member, so ordering is readable. */
    private fun body(file: String, signature: String): String {
        val start = file.indexOf(signature)
        assertTrue(start >= 0, "$signature is gone, so this finding must be re-measured")
        val end = listOf("\n    /**", "\n    @Synchronized", "\n    private fun ", "\n}")
            .map { file.indexOf(it, start) }
            .filter { it > start }
            .minOrNull() ?: file.length
        return file.substring(start, end)
    }

    @Test
    fun `a confirmed lift opens the challenge without asking for a signature first`() {
        val entry = body(responder, "fun onMotionConfirmed(")
        assertTrue(
            entry.contains("fun onMotionConfirmed(context: Context, eventId: String)"),
            "the Motion entry point still demands a signature before it will act, so an ordinary " +
                "confirmed lift can keep its screen open",
        )
        assertTrue(
            entry.contains("SnatchCoordinator.begin("),
            "the Motion entry point no longer opens the challenge at all",
        )
        assertFalse(
            entry.contains("snatchSignature"),
            "the challenge is still conditional on the measured signature, so a confirmed lift that " +
                "does not match the classifier takes the immediate capture-and-send path",
        )
    }

    @Test
    fun `the challenge is opened when the movement is confirmed, not after the signature window`() {
        val observe = body(service, "private fun observe(")
        assertTrue(
            observe.contains("respondToMotion(confirmedEventId)") ||
                observe.contains("TableModeResponder.onMotionConfirmed("),
            "the confirmation only reports the event; the challenge is still opened by a later " +
                "signature sample, so the screen stays open while the classifier waits",
        )
        assertFalse(
            observe.contains("settleSignatureIfFixed("),
            "the response still waits for the signature's follow-up window before it can lock",
        )
        assertTrue(
            service.contains("pendingStrictCheckEventId"),
            "the strict-mode verdict slot is gone, so an undecided window can no longer be settled " +
                "when its last possible verdict moment arrives (owner decision 2026-12-12)",
        )
        assertTrue(
            service.contains("SnatchSignaturePolicy.classify("),
            "the strict mode no longer judges the measured gesture before the challenge may open, " +
                "so ordinary movement locks again (owner decision 2026-12-12)",
        )
    }

    @Test
    fun `a known safe zone sends nothing even when the quiet rule does not call it quiet`() {
        val fire = body(responder, "private fun fire(")
        assertTrue(
            fire.contains("insideKnownSafeZone("),
            "the delayed path still decides the siren and the message with the freshness rule alone, " +
                "so a stale inside reading can send from the owner's own home",
        )
        val gateAt = protection.indexOf("val motionInsideSafeZone")
        assertTrue(gateAt > 0, "the Motion alert gate is gone, so this finding must be re-measured")
        val gate = protection.substring(
            gateAt,
            protection.indexOf("\n", protection.indexOf("quietInSafeZone", gateAt))
                .let { if (it < 0) protection.length else it },
        )
        assertTrue(
            gate.contains("insideKnownSafeZone("),
            "a Motion inside a known safe zone can still send its message when the quiet reading is " +
                "stale or the zone guard is switched off; the strict zone question must decide",
        )
    }

    @Test
    fun `nothing is captured or sent before the proof window ends`() {
        val begin = body(coordinator, "fun begin(")
        assertFalse(
            begin.contains("requestCaptureForEvent("),
            "the coordinator still asks for a photo at the moment of the grab",
        )
        assertFalse(
            begin.contains("captureForEvent("),
            "the coordinator still asks the service for evidence at the moment of the grab",
        )
        assertFalse(
            begin.contains("AlertRuntime.alert("),
            "the coordinator still sends an alert at the moment of the grab",
        )
    }

    @Test
    fun `the delayed branch re-asks the challenge before it can capture`() {
        val fire = body(responder, "private fun fire(")
        val beginAt = fire.indexOf("SnatchCoordinator.begin(")
        val captureAt = fire.indexOf("captureForEvent(")
        assertTrue(beginAt > 0, "the delayed branch no longer re-asks the challenge")
        assertTrue(
            captureAt < 0 || beginAt < captureAt,
            "the delayed branch captures before it asks whether the challenge owns the event",
        )
        assertFalse(
            fire.contains("snatchSignature"),
            "the delayed branch still treats the signature as the gate instead of the confirmation",
        )
    }
}
