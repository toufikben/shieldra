package com.shieldra.app.docs

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Owner report 2026-12-02: on the Protection screen the Save button is "static" — a press that
 * changes nothing visible, so the owner cannot tell whether anything happened.
 *
 * Two separate faults sit behind that report, and both are statements about the screen's own
 * structure rather than about a value a unit test can compute:
 *
 * 1. **The form offers a save when there is nothing to save.** The draft is compared to nothing, so
 *    Save is always enabled: pressing it re-stores an identical record, the runtime re-arms what was
 *    already armed, and the screen answers with silence — because nothing did happen.
 * 2. **The host says nothing after a real save either.** `onSave` applies the settings and returns;
 *    the screen stays exactly as it was, so even the case that did work read as a dead button.
 *
 * The rule the owner is asking for is that a press either does something it can see, or is visibly
 * unavailable. This test pins both halves, plus the one other press on that page that failed in
 * silence (`RetentionScreen`'s "run now"); `SnatchImmediateLockTruthTest` holds the ordering of the
 * grab the same way.
 */
class SettingsResponsivenessTruthTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private fun source(path: String): String =
        File(root, "app/src/main/kotlin/com/shieldra/$path").readText()

    private val form: String by lazy { source("app/presentation/screen/settings/ProtectionSetupScreen.kt") }
    private val host: String by lazy { source("app/navigation/ShieldraNavHost.kt") }

    /**
     * A bounded slice of a file starting at [signature]. Bounded on purpose: the host is one long
     * composable, so "the rest of the file" would let a snackbar belonging to another screen satisfy
     * a claim about this one.
     */
    private fun window(file: String, signature: String, size: Int): String {
        val start = file.indexOf(signature)
        assertTrue(start > 0, "$signature is gone, so this finding must be re-measured")
        return file.substring(start, minOf(file.length, start + size))
    }

    @Test
    fun `the protection form tells whether the draft differs from what is stored`() {
        assertTrue(
            form.contains("draft != openedWith"),
            "the form compares its draft to nothing, so Save is offered on an untouched form: the " +
                "press re-stores an identical record and answers with silence (owner report 2026-12-02)",
        )
    }

    @Test
    fun `save is unavailable while the form is untouched`() {
        val save = window(form, "text = stringResource(R.string.protection_save),", 700)
        assertTrue(
            save.contains("enabled = dirty"),
            "Save is drawn enabled while the draft equals the stored settings, so the owner has a " +
                "button that cannot change anything (owner report 2026-12-02)",
        )
    }

    @Test
    fun `cancel stays available because it is this screen's only way out`() {
        val cancel = window(form, "text = stringResource(R.string.action_cancel),", 700)
        assertTrue(
            !cancel.contains("enabled = dirty"),
            "Cancel is gated on the dirty flag, but this form has no top back arrow, so an untouched " +
                "form would have no visible way out (owner report 2026-12-02)",
        )
        assertTrue(
            cancel.contains("draft = openedWith"),
            "Cancel leaves without discarding the draft, so re-entering the form resurrects edits " +
                "the owner had dropped (owner report 2026-12-02)",
        )
    }

    @Test
    fun `a save closes the draft so the form stops offering another`() {
        val save = window(form, "text = stringResource(R.string.protection_save),", 700)
        assertTrue(
            save.contains("openedWith = draft"),
            "a successful save leaves the draft marked as unsaved, so the form keeps offering a save " +
                "that changes nothing — the same dead button after the press (owner report 2026-12-02)",
        )
    }

    @Test
    fun `arming from the form marks the draft as stored`() {
        val arm = window(form, "onArmToggle(draft)", 400)
        assertTrue(
            arm.contains("openedWith = draft"),
            "Arm stores the draft and then this form still reads as unsaved, so Save stays lit for " +
                "settings that are already in storage (owner report 2026-12-02)",
        )
    }

    @Test
    fun `the host confirms a save instead of leaving the screen silent`() {
        val save = window(host, "onSave = { incoming ->", 1400)
        assertTrue(
            save.contains("showSnackbar"),
            "the host applies the settings and says nothing, so an owner who pressed Save cannot tell " +
                "a write from a dead button (owner report 2026-12-02)",
        )
        assertTrue(
            save.contains("protectionSavedMessage"),
            "the save's confirmation must be the protection form's own line, not a message borrowed " +
                "from another screen (owner report 2026-12-02)",
        )
    }

    @Test
    fun `a failed manual sweep is stated instead of swallowed`() {
        val runNow = window(host, "onRunNow = {", 1400)
        assertTrue(
            runNow.contains("retentionRunFailedMessage"),
            "a sweep that returned nothing (no storage, a thrown exception) leaves the screen showing " +
                "the previous report and no line of failure, so the press reads as one that did " +
                "nothing at all (owner report 2026-12-02)",
        )
    }
}
