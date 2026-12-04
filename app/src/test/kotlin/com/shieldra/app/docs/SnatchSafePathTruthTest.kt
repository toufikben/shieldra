package com.shieldra.app.docs

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner decisions of 2026-12-03, the ones that are about *where a call sits* rather than a number.
 *
 * 1. A refused snatch challenge (no secure lock, no force-lock permission) must stop. The old
 *    responder fell through to the ordinary response, which sends the alert at once — so the one
 *    phone that could not be locked was also the one that told a thief it reports on him.
 * 2. The siren follows the owner's switch; the vibration and the notice never do.
 * 3. The siren is a generated tone, not the phone's own alarm ringtone, which was too quiet to be
 *    the loud alarm the product promises.
 * 4. The demand channel is silent: sound is [Siren]'s job, once, and only when the owner asked.
 * 5. The safe-zone check for the snatch ignores freshness and the zone-guard switch: a stale
 *    "inside" reading must still keep the phone unlocked.
 */
class SnatchSafePathTruthTest {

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
        val end = listOf("\n    /**", "\n    @Synchronized", "\n    private fun ", "\n}")
            .map { file.indexOf(it, start) }
            .filter { it > start }
            .minOrNull() ?: file.length
        return file.substring(start, end)
    }

    @Test
    fun `a refused snatch stops before the response plan can send`() {
        val entry = body(responder, "fun onMotionConfirmed(")
        val refusedAt = entry.indexOf("REFUSED")
        assertTrue(
            refusedAt > 0,
            "the Motion entry point no longer distinguishes a refused challenge, so a phone that " +
                "cannot lock falls through to the immediate alert",
        )
        val planAt = entry.indexOf("MotionResponsePlan.of(")
        assertTrue(planAt > refusedAt, "the response plan is read before the refusal is handled")
        assertTrue(
            entry.substring(refusedAt, planAt).contains("return"),
            "the refusal falls through to the owner's response plan, which sends the alert at once",
        )
    }

    @Test
    fun `the delayed response also stops when the snatch is refused`() {
        val fire = body(responder, "private fun fire(")
        val refusedAt = fire.indexOf("REFUSED")
        assertTrue(refusedAt > 0, "the delayed response no longer handles a refused challenge")
        val sirenAt = fire.indexOf("Siren.start(")
        assertTrue(sirenAt > refusedAt, "the refusal is handled after the siren can already sound")
        assertTrue(
            fire.substring(refusedAt, sirenAt).contains("return"),
            "a refused challenge still falls through to the siren and the alert",
        )
    }

    @Test
    fun `the siren follows the owner's sound switch`() {
        assertTrue(
            coordinator.contains("settings.snatchSoundEnabled") ||
                coordinator.contains("snatchSoundEnabled"),
            "the coordinator never reads the owner's sound choice, so the siren cannot be off",
        )
    }

    @Test
    fun `the siren is a generated tone, not the phone's alarm ringtone`() {
        val siren = source("protection/Siren.kt")
        assertTrue(
            siren.contains("R.raw.snatch_siren"),
            "the siren still borrows the device's alarm ringtone, which was too quiet to hear",
        )
        assertFalse(
            siren.contains("RingtoneManager"),
            "the siren still resolves a RingtoneManager URI instead of the generated tone",
        )
    }

    @Test
    fun `the demand channel cannot sound on its own`() {
        val demand = source("protection/SnatchDemand.kt")
        assertTrue(
            demand.contains("setSound(null"),
            "the demand channel still owns a sound, so turning the siren off does not silence it",
        )
        assertFalse(
            demand.contains("RingtoneManager"),
            "the demand channel still resolves the device's alarm ringtone",
        )
    }

    @Test
    fun `the snatch zone check ignores freshness and the zone guard switch`() {
        val runtime = source("protection/ProtectionRuntime.kt")
        val check = body(runtime, "fun insideKnownSafeZone(")
        assertFalse(
            check.contains("geofenceEnabled"),
            "the snatch zone check still honours the zone-guard switch, so switching it off can lock " +
                "a phone that is known to be inside a safe zone",
        )
        assertFalse(
            check.contains("isFresh"),
            "the snatch zone check still rejects a stale inside reading, so a thief can wait for the " +
                "sampler to age out and get a lock inside the owner's own home",
        )
        assertTrue(
            check.contains("blocksSnatch("),
            "the snatch zone check does not use the stricter safe-zone rule",
        )
    }
}
