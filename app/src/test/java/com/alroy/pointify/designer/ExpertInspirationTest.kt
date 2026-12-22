package com.alroy.pointify.designer

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertInspirationTest {
    @Test
    fun rejectsUnsupportedDictionaryWordsAndKeepsCanonicalInput() = runBlocking {
        val lexicon = ExpertPromptLexicon(mapOf("red" to 3, "fire" to 4, "blue" to 5), emptyMap())
        val suggestions = verifiedExpertInspiration(listOf("אש אדומה")) { lexicon.inspect(it) }
        assertEquals(listOf(DesignerSuggestion("אש אדומה", "red fire")), suggestions)
        assertTrue(suggestions.all { lexicon.inspect(it.value).modelPrompt == it.value })
    }

    @Test
    fun missingDictionaryNeverProducesSuggestions() = runBlocking {
        assertTrue(verifiedExpertInspiration(emptyList()) { null }.isEmpty())
    }
}
