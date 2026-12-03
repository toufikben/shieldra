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

    /**
     * Every locale actually shipped in this batch. values-fr is a lock-screen notice, not an app
     * locale; a locale is added here only after all 691 keys have been translated. Adding one with
     * missing keys would silently fall back to English on an Arabic-shaped screen.
     */
    private val locales = listOf("values-ar", "values-de", "values-es", "values-fr-rCA", "values-hi")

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
        val expected = mapOf(
            "values-ar" to "ARABIC", "values-de" to "GERMAN", "values-es" to "SPANISH",
            "values-fr-rCA" to "FRENCH_CANADA", "values-hi" to "HINDI",
        )
        for (locale in locales) {
            val constant = expected[locale]
                ?: error("add the AppLanguage constant for $locale to this table")
            assertTrue(appLanguage.contains("$constant("), "AppLanguage has no $constant entry")
            assertTrue(picker.contains("AppLanguage.$constant"), "the language picker does not offer $constant")
        }
    }

    @Test
    fun translated_text_keeps_commands_and_macros_verbatim() {
        // A machine translator turned "/wipe confirm" into "/wipe bestätigen" in German. An owner
        // who copies that into Telegram sends an unknown command, so a wrong answer on an irreversible
        // action is an app bug, not a cosmetic translation issue.
        val englishBody = english.lowercase()
        val commands = listOf(
            "/wipe", "/wipe confirm", "/wipe cancel", "/locate", "/photo", "/status",
            "/alarm", "/stopalarm", "/track on", "/track off", "/lost", "/found",
            "%1\$d", "%1\$s", "%2\$d", "%2\$s",
        )
        for (locale in locales) {
            val body = strings(locale).lowercase()
            for (command in commands) {
                assertTrue(
                    englishBody.contains(command.lowercase()),
                    "the English source no longer contains $command; re-read the commands before asserting",
                )
                assertTrue(
                    body.contains(command.lowercase()),
                    "$locale dropped the literal command $command; the owner would send a command the app cannot read",
                )
            }
        }
    }

    @Test
    fun no_locale_contains_private_use_or_surrogate_characters() {
        // A translation service left U+E000 from an internal placeholder in a French string, which
        // makes AAPT fail the whole build with "Invalid unicode escape sequence".
        for (locale in locales) {
            for (character in strings(locale)) {
                val code = character.code
                assertTrue(
                    code !in 0xD800..0xDFFF && code !in 0xE000..0xF8FF,
                    "$locale contains U+${code.toString(16).uppercase()}, which Android cannot compile",
                )
            }
        }
    }

    @Test
    fun no_locale_leaves_an_unescaped_apostrophe_in_a_string_body() {
        // AAPT rejects a raw apostrophe inside a string body as an invalid unicode escape; the
        // English source escapes every one, so a locale that fails to do so fails the whole build.
        for (locale in locales) {
            val bodies = Regex("""<string\s+name="[^"]+"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(strings(locale)).map { it.groupValues[1] }
            for (body in bodies) {
                assertFalse(
                    Regex("""(?<!\\)'""").containsMatchIn(body),
                    "$locale has an unescaped apostrophe, which Android cannot compile",
                )
            }
        }
    }

    /** The body of `name { ... }` in a Gradle script, with nested braces balanced. */
    private fun block(text: String, name: String): String? {
        val open = Regex("""\b$name\s*\{""").find(text)?.range?.last ?: return null
        var depth = 1
        var index = open + 1
        while (index < text.length && depth > 0) {
            when (text[index]) {
                '{' -> depth++
                '}' -> depth--
            }
            index++
        }
        return if (depth == 0) text.substring(open + 1, index - 1) else null
    }

    @Test
    fun the_app_bundle_carries_every_locale_in_the_base_apk() {
        // Play installs only the language splits that match the phone's own language. A phone set to
        // English therefore gets split_config.en.apk alone, and every other language the picker
        // offers falls back to English with no error at all — the picker looks broken because it is.
        // Turning the language split off puts every shipped locale in the base APK, which is what an
        // in-app picker needs. This is checked here because no unit test can see Play's split choice.
        val build = File(root, "app/build.gradle.kts").readText()
        val bundle = block(build, "bundle")
        assertTrue(bundle != null, "app/build.gradle.kts has no bundle block, so Play splits languages")
        val language = block(bundle!!, "language")
        assertTrue(language != null, "the bundle block does not configure language splits")
        assertTrue(
            Regex("""enableSplit\s*=\s*false""").containsMatchIn(language!!),
            "language splits are on: a Play install carries only the phone's language and the picker " +
                "cannot switch to any other, so every other language silently renders English",
        )
    }

    @Test
    fun the_locale_config_lists_every_shipped_locale() {
        // Android 13's per-app language screen reads this file. A missing locale is not offered there
        // even though the picker inside the app has it, and the two lists drift apart silently.
        val config = File(root, "app/src/main/res/xml/locales_config.xml").readText()
        val declared = Regex("""<locale\s+android:name="([^"]+)"\s*/>""")
            .findAll(config).map { it.groupValues[1] }.toSet()
        val shipped = locales.map { it.removePrefix("values-").replace("-r", "-") }.toSet() + "en"
        assertEquals(
            shipped,
            declared,
            "locales_config.xml and the shipped resource directories disagree; Android 13 would hide a language",
        )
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
