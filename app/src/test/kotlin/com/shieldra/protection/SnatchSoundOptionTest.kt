package com.shieldra.protection

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner decision 2026-12-03: the siren is a choice, and the default is vibration only.
 *
 * The phone's default alarm tone was so quiet that the siren promised in the settings text was
 * barely audible. The challenge now always vibrates and shows the notice; the loud tone is the
 * owner's switch, and it starts off so a snatch in a meeting or a sleeping house does not turn the
 * phone into the loudest thing in the room without the owner asking for it.
 */
class SnatchSoundOptionTest {

    @Test
    fun `the siren is off by default so the challenge is vibration only`() {
        assertFalse(ProtectionSettings().snatchSoundEnabled)
    }

    @Test
    fun `turning the siren off weakens the challenge and asks for the screen lock`() {
        val loud = ProtectionSettings(armed = true, snatchSoundEnabled = true)
        assertTrue(ProtectionChange.weakens(loud, loud.copy(snatchSoundEnabled = false)))
        // Turning it on adds noise, never protection, so it is not a weakening.
        assertFalse(ProtectionChange.weakens(loud.copy(snatchSoundEnabled = false), loud))
    }

    @Test
    fun `the sound choice crosses a bundle boundary with the rest of the settings`() {
        val settings = ProtectionSettings(
            armed = true,
            snatchLockEnabled = true,
            snatchIntervalMinutes = 25,
            snatchSoundEnabled = true,
        )

        val bytes = ByteArrayOutputStream().use { buffer ->
            ObjectOutputStream(buffer).use { it.writeObject(settings) }
            buffer.toByteArray()
        }
        val restored = ByteArrayInputStream(bytes).use { input ->
            ObjectInputStream(input).use { it.readObject() as ProtectionSettings }
        }

        assertEquals(settings, restored)
        assertTrue(restored.snatchSoundEnabled)
        assertEquals(25, restored.snatchIntervalMinutes)
    }
}
