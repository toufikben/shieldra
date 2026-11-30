package com.shieldra.app.docs

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner order 2026-11-30: the app ships many languages. Android silently falls back to English for a
 * missing key, so a translated locale can look fine while showing English in one corner. These
 * assertions check the structural contract for every shipped locale, before a device is involved.
 */
class LocaleCompletenessTest {

    private val root: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "app/src/main").isDirectory }
            ?: error("no app module above ${File("").absolutePath}")
    }

    private fun strings(locale: String): String =
        File(root, "app/src/main/res/$locale/strings.xml").readText()

    private fun keys(text: String): Set<String> =
        Regex("""<string\s+name="([^"]+)"""").findAll(text).map { it.groupValues[1] }.toSet()

    private val english by lazy { strings("values") }
    private val englishKeys by lazy { keys(english) }

    /** Every locale the owner asked to ship. values-fr is a lock-screen notice, not an app locale. */
    private val locales = listOf(
        "values-ar", "values-de", "values-es", "values-fr-ca", "values-hi",
        "values-id", "values-it", "values-ja", "values-ko", "values-pt",
        "values-ru", "values-tr", "values-ur", "values-zh-rCN", "values-zh-rTW",
    )

    @Test
    fun every_ship_locale_has_exactly_the_english_keys() {
        for (locale in locales) {
            val file = File(root, "app/src/main/res/$locale/strings.xml")
            assertTrue(file.isFile, "$locale was requested but no resource directory was shipped")
            assertEquals(
                englishKeys,
                keys(strings(locale)),
                "$locale has missing or extra keys; Android would silently fall back to English",
            )
        }
    }

    @Test
    fun every_locale_keeps_every_format_token_in_place() {
        fun tokens(text: String): Map<String, List<String>> =
            Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(text).associate { m ->
                    m.groupValues[1] to Regex("""%(?:\d+\$)?[ds]""").findAll(m.groupValues[2])
                        .map { it.value }.toList()
                }
        val expected = tokens(english)
        for (locale in locales) {
            val actual = tokens(strings(locale))
            for ((key, formats) in expected) {
                assertEquals(
                    formats,
                    actual[key],
                    "$locale changed the arguments of $key, so a formatted sentence would crash or print %1\$s",
                )
            }
        }
    }

    @Test
    fun every_locale_actually_differs_from_english() {
        fun values(text: String) = Regex("""<string\s+name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
        val englishValues = values(english)
        for (locale in locales) {
            val actual = values(strings(locale))
            val translated = actual.count { (key, value) -> englishValues[key] != value }
            assertTrue(translated > englishKeys.size / 2,
                "$locale looks untranslated: only $translated of ${englishKeys.size} values differ from English")
        }
    }

    @Test
    fun the_language_picker_offers_every_shipped_locale() {
        val appLanguage = File(root, "app/src/main/kotlin/com/shieldra/app/settings/AppSettings.kt").readText()
        val picker = File(root, "app/src/main/kotlin/com/shieldra/app/navigation/ShieldraNavHost.kt").readText()
        for (locale in locales) {
            val constant = locale.removePrefix("values-").replace("-r", "_").uppercase()
            assertTrue(appLanguage.contains("$constant("), "AppLanguage has no $constant entry")
            assertTrue(picker.contains("AppLanguage.$constant"), "the language picker does not offer $constant")
        }
    }

    @Test
    fun no_locale_declares_a_literal_english_fallback() {
        for (locale in locales) {
            val text = strings(locale)
            assertFalse(text.contains("tools:ignore=\"MissingTranslation\""),
                "$locale disables the missing-translation check instead of translating")
        }
    }
}
