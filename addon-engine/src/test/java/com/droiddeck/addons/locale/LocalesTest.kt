package com.droiddeck.addons.locale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalesTest {
    private val locales = Locales(
        mapOf(
            "en" to mapOf("hello" to "Hello {1}", "items.one" to "{1} item", "items.other" to "{1} items", "only" to "English"),
            "de" to mapOf("hello" to "Hallo {1}", "items.one" to "{1} Eintrag", "items.other" to "{1} Einträge"),
        ),
        default = "en",
    )

    @Test fun translationsFallBackToTheDefaultLanguage() {
        val de = locales.translator(listOf("de-AT"))
        assertEquals("Hallo Deck", de.text("hello", listOf("Deck")))
        assertEquals("1 Eintrag", de.text("items", listOf(1)))
        assertEquals("3 Einträge", de.text("items", listOf(3)))
        assertEquals("English", de.text("only"))
        assertEquals("missing", de.text("missing"))
        assertEquals("Hallo {1}", de.resolve("@locale:hello"))
        assertEquals("plain", de.resolve("plain"))
        assertTrue(de.has("items"))
        assertFalse(de.has("missing"))
        assertEquals(setOf("hello", "items", "only"), locales.keys)
    }

    @Test fun anUnknownLanguageGetsTheDefault() {
        assertEquals("Hello you", locales.translator(listOf("fr", "ja")).text("hello", listOf("you")))
    }
}
