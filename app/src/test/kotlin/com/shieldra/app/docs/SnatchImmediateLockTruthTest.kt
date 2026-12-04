package com.shieldra.app.docs

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Owner decisions of 2026-12-01, both of them about the same second.
 *
 * 1. A confirmed snatch must close the phone at once, whatever the owner's response plan says. The
 *    plan's grace window exists so that picking your own phone up does nothing; a measured snatch is
 *    the opposite case, and routing it through `waitForOwnerUnlock` put up to thirty seconds between
 *    the grab and the lock `promised by the product text.
 *
 * 2. Nothing leaves the phone at that moment. The coordinator used to send one text line the second
 *    the screen locked, which told a thief a few steps away that the phone reports on him and spent
 *    the channel that should have reached the owner later. The screen closes, the demand sits on it
 *    and the alarm sounds; the evidence starts only when the owner's own window runs out, and that
 *    window is the cadence he chose (five to thirty minutes), not a second fixed number.
 *
 * Both are statements about where a call sits in a sequence, which is exactly what a source check can
 * hold still: `SnatchPolicy` is pure and tested, these two are the ordering.
 */
class SnatchImmediateLockTruthTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private fun source(path: String): String =
        File(root, "app/src/main/kotlin/com/shieldra/$path").readText()

    private val responder: String by lazy { source("protection/TableModeResponder.kt") }
    private val coordinator: String by lazy { source("protection/SnatchCoordinator.kt") }

    /** The body of one function, from its signature to the next member, so ordering is readable. */
    private fun body(file: String, signature: String): String {
        val start = file.indexOf(signature)
        assertTrue(start > 0, "$signature is gone, so this finding must be re-measured")
        // The next member begins at whichever of these comes first: a doc comment or a modifier.
        val end = listOf("\n    /**", "\n    @Synchronized", "\n    private fun ", "\n}")
            .map { file.indexOf(it, start) }
            .filter { it > start }
            .minOrNull() ?: file.length
        return file.substring(start, end)
    }

    @Test
    fun `a confirmed snatch closes the phone before the response plan is consulted`() {
        val entry = body(responder, "fun onMotionConfirmed(")
        val lockAt = entry.indexOf("SnatchCoordinator.begin(")
        val planAt = entry.indexOf("MotionResponsePlan.of(")
        assertTrue(lockAt > 0, "the Motion entry point no longer opens the snatch challenge at all")
        assertTrue(
            planAt < 0 || lockAt < planAt,
            "the challenge is opened after the owner's response plan has been read, so a snatch waits " +
                "for the grace window - up to thirty seconds with the screen open in a thief's hand",
        )
    }

    @Test
    fun `nothing leaves the phone at the moment the screen closes`() {
        val begin = body(coordinator, "fun begin(")
        val confirmAt = begin.indexOf("SnatchPolicy.begin(")
        assertTrue(confirmAt > 0, "the coordinator no longer begins an incident, so this must be re-measured")
        // The one send this file is allowed to make at t=0 is the alarm and the demand, neither of
        // which leaves the phone. An alert dispatch is a message to the owner's channels.
        val untilFirstSchedule = begin.substring(confirmAt, begin.indexOf("SnatchReceiver.schedule(", confirmAt))
        assertTrue(
            !untilFirstSchedule.contains("AlertRuntime.alert("),
            "a snatch still sends an alert the second the screen closes, which tells a thief standing " +
                "over the phone that it reports on him and spends the channel the owner needs later",
        )
    }

    @Test
    fun `the wait before evidence is the cadence the owner chose`() {
        assertTrue(
            coordinator.contains("SnatchPolicy.proofWindowMs("),
            "the coordinator computes its own wait instead of asking the owner's cadence, so the " +
                "sentence the settings screen shows can disagree with what really happens",
        )
        assertTrue(
            coordinator.contains("proofWindowMs = proofWindowMs"),
            "the incident is not given the window it must wait, so the store falls back to a fixed one",
        )
    }

    @Test
    fun `the phone keeps demanding proof while the window is open`() {
        val tick = body(coordinator, "fun onTick(")
        assertTrue(
            tick.contains("soundAlarm(app") && tick.contains("SnatchAlerts.proofWindow(app"),
            "a tick inside the proof window no longer re-arms the alarm and the vibration, so an owner " +
                "a few steps away hears one beep and comes back to evidence already sent",
        )
        // A re-arm must also stop where the window stops: re-arming from a check at minute three of a
        // five-minute window with the whole window as its bound would buzz two minutes past the
        // escalation, into the phase that is supposed to be the real theft response.
        assertTrue(
            tick.contains("SnatchPolicy.remainingProofMs(current, nowMs)"),
            "the tick re-arms the vibration for the whole window instead of what is left of it, so the " +
                "buzz outlives the window it was asking for",
        )
        val check = body(coordinator, "fun onCheck(")
        assertTrue(
            check.contains("soundAlarm(app"),
            "the early checks no longer re-raise the alarm, so the reminders at 20 s, 60 s, 3 min and " +
                "5 min are gone",
        )
        assertTrue(
            check.contains("SnatchPolicy.remainingProofMs(current, nowMs)"),
            "an early check re-arms the vibration for the whole window instead of what is left of it",
        )
        assertTrue(
            !check.contains("requestCaptureForEvent(") && !check.contains("AlertRuntime.alert("),
            "an early check captures or sends, which must stay the ladder tick's decision alone",
        )
    }

    @Test
    fun `the demand notice counts down the window the owner chose`() {
        val demand = source("protection/SnatchDemand.kt")
        assertTrue(
            demand.contains("incident.startedAtMs + incident.proofWindowMs"),
            "the lock-screen countdown still runs to a fixed figure instead of the window the owner " +
                "chose, so the notice contradicts the wait the phone is actually keeping",
        )
    }

    @Test
    fun `the proof window survives a reboot with the incident`() {
        val store = source("protection/SnatchStore.kt")
        assertTrue(
            store.contains("KEY_PROOF_WINDOW") && store.contains("putLong(KEY_PROOF_WINDOW"),
            "the incident's own window is not persisted, so a reboot silently restores a different wait",
        )
    }
}
