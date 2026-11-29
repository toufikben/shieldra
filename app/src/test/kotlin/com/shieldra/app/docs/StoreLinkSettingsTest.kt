package com.shieldra.app.docs

import com.shieldra.app.presentation.settings.StoreLink
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Owner order (2026-11-29): the Settings screen must show the app's Play link as a card, with a QR
 * image and a working copy button. The link is a fact about where this app is distributed, not a
 * marketing sentence, so it is held in one constant and both the card and the QR are checked against
 * it.
 */
class StoreLinkSettingsTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private fun source(relative: String): String = File(root, "app/src/main/kotlin/$relative").readText()

    private fun resource(relative: String): String = File(root, "app/src/main/res/$relative/strings.xml").readText()

    private fun stringValue(name: String, relative: String): String? =
        Regex("<string name=\"$name\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .find(resource(relative))?.groupValues?.get(1)

    private val settingsScreen by lazy {
        source("com/shieldra/app/presentation/screen/settings/SettingsScreen.kt")
    }

    @Test
    fun the_link_is_the_play_listing_of_this_package() {
        assertEquals(
            "https://play.google.com/store/apps/details?id=com.shieldra.app",
            StoreLink.URL,
            "the copy button and the QR would point at a different app than the one the owner installed",
        )
    }

    @Test
    fun the_settings_screen_shows_the_qr_and_a_copy_button() {
        assertTrue(
            settingsScreen.contains("StoreLinkCard("),
            "there is no store-link card in Settings, so neither the QR nor the link is on screen",
        )
        assertTrue(
            settingsScreen.contains("R.drawable.store_qr"),
            "the card has no QR image, so the owner has nothing to scan",
        )
        assertTrue(
            settingsScreen.contains("StoreLink.URL"),
            "the card does not display the stored link, so a copy button could copy something else",
        )
        assertTrue(
            settingsScreen.contains("LocalClipboardManager") &&
                settingsScreen.contains("clipboard.setText(AnnotatedString(StoreLink.URL))"),
            "the card has no clipboard write of the stored link, so 'copy' is a claim with no action",
        )
        assertTrue(
            Regex("""SettingsSection\.About[\s\S]{0,1600}?StoreLinkCard\(""").containsMatchIn(settingsScreen),
            "the card is not in the About section, so the owner will not find it beside About Shieldra",
        )
    }

    @Test
    fun the_qr_file_exists_and_is_a_real_image() {
        val qr = File(root, "app/src/main/res/drawable-nodpi/store_qr.png")
        assertTrue(qr.isFile && qr.length() > 1_000, "no QR image shipped; scanning it would show nothing")
        val header = qr.readBytes().copyOf(8)
        assertEquals(
            listOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).map { it.toByte() },
            header.toList(),
            "the QR asset is not a PNG",
        )
    }

    @Test
    fun both_languages_name_the_card_and_its_copy_action() {
        for (locale in listOf("values", "values-ar")) {
            for (name in listOf("settings_store_title", "settings_store_copy", "settings_store_copied")) {
                assertTrue(
                    stringValue(name, locale)?.isNotBlank() == true,
                    "$locale is missing $name, so the card cannot be labelled in that language",
                )
            }
        }
    }
}
