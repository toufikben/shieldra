package com.shieldra.app.docs

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner order 2026-11-29: every sentence the app sends to the owner's Telegram chat — including the
 * two-step /wipe dialog — belongs in strings.xml, in both languages. A reply hard-coded in Kotlin is
 * invisible to the translator, so an Arabic phone answers in English.
 */
class TelegramReplyStringsTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private fun source(relative: String): String = File(root, "app/src/main/kotlin/$relative").readText()

    private fun resource(locale: String): String =
        File(root, "app/src/main/res/$locale/strings.xml").readText()

    private val poller by lazy { source("com/shieldra/protection/RemoteCommandPoller.kt") }

    private val keys = listOf(
        "telegram_reply_track_off",
        "telegram_reply_track_on",
        "telegram_reply_no_location",
        "telegram_reply_no_photo",
        "telegram_reply_alarm_on",
        "telegram_reply_alarm_off",
        "telegram_reply_lost_shown",
        "telegram_reply_lost_cleared",
        "telegram_reply_wipe_off",
        "telegram_reply_wipe_no_plan",
        "telegram_reply_wipe_opened",
        "telegram_reply_wipe_erasing",
        "telegram_reply_wipe_refused",
        "telegram_reply_wipe_failed",
        "telegram_reply_wipe_cancelled",
        "telegram_reply_wipe_expired",
        "telegram_reply_wipe_nothing_waiting",
        "telegram_reply_wipe_gates_closed",
        "telegram_status_header",
        "telegram_status_armed",
        "telegram_status_battery",
        "telegram_status_network",
        "telegram_network_offline",
        "telegram_network_wifi",
        "telegram_network_mobile",
        "telegram_network_other",
        "telegram_network_unknown",
    )

    @Test
    fun every_reply_comes_from_a_resource_in_both_languages() {
        for (locale in listOf("values", "values-ar")) {
            val strings = resource(locale)
            for (key in keys) {
                assertTrue(
                    Regex("""<string name="$key"[^>]*>[^<]+</string>""").containsMatchIn(strings),
                    "$locale has no value for $key",
                )
            }
        }
    }

    @Test
    fun no_reply_sentence_is_hard_coded_in_the_poller() {
        assertFalse("SHIELDRA: " in poller, "reply sentences are still typed into the Kotlin poller")
        assertFalse("SHIELDRA status" in poller, "the status header is still typed into the Kotlin poller")
        assertFalse("SHIELDRA" == poller.substringAfter("replyPhoto(chat, jpeg, ")
            .substringBefore(")").trim().trim('"'), "the photo caption is still typed into the Kotlin poller")
        for (sentence in listOf("Armed: ", "Battery: ", "Network: ")) {
            assertFalse(sentence in poller, "$sentence is still typed into the Kotlin poller")
        }
    }

    @Test
    fun the_poller_reads_every_reply_key_it_needs() {
        // Some keys are read inside TelegramReplies, not in the poller itself. Together the two
        // files must name every key; a resource named in neither is dead text.
        val readers = poller + source("com/shieldra/protection/TelegramReplies.kt")
        for (key in keys) {
            assertTrue(
                readers.contains("R.string.$key"),
                "neither the poller nor TelegramReplies reads $key, so the resource is dead text",
            )
        }
    }
}
