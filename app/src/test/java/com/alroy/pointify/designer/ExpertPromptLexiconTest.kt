package com.alroy.pointify.designer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertPromptLexiconTest {
    private val vocabulary = listOf("blue", "dragon", "red", "flame", "top-down")
        .mapIndexed { index, word -> word to index + 3 }.toMap()
    private val lexicon = ExpertPromptLexicon(
        vocabulary,
        mapOf(
            "דרקון כחול" to "blue dragon",
            "dragon azul" to "blue dragon",
            "להבה" to "flame",
            "rojo" to "red",
            "unknown-alias" to "red unsupported"
        )
    )

    @Test
    fun validatesEnglishHebrewSpanishAndMixedWithTheSameVocabulary() {
        for (text in listOf("blue dragon", "דרקון כחול", "dragón azul")) {
            val report = lexicon.inspect(text)
            assertEquals(text, report.original)
            assertEquals("blue dragon", report.modelPrompt)
            assertTrue(report.words.all(ExpertPromptWord::supported))
        }
        assertEquals("red flame top-down", lexicon.inspect("rojo, לֶהָבָה top-down").modelPrompt)
    }

    @Test
    fun marksUnsupportedTextAndDoesNotSilentlyDiscardIt() {
        val report = lexicon.inspect("dragón azul blorp unknown-alias")
        assertEquals(listOf(true, false, false), report.words.map(ExpertPromptWord::supported))
        assertNull(report.modelPrompt)
        assertNull(lexicon.inspect("red 🐉").modelPrompt)
    }

    @Test
    fun appliesTheActualTokenBudgetAfterTranslation() {
        val report = lexicon.inspect(
            java.util.Collections.nCopies(7, "dragón azul").joinToString(" ")
        )
        assertTrue(report.overLimit)
        assertNull(report.modelPrompt)
    }
}
