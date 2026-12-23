package com.alroy.pointify.designer

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertInspirationTest {
    @Test
    fun onlySupportedLocalizedExpertPromptsRemainInTheInputLanguage() = runBlocking {
        val words = listOf("red", "fire", "green", "leaf", "blue")
        val aliases = mapOf(
            "אש אדומה" to "red fire",
            "עלה ירוק" to "leaf green",
            "fuego rojo" to "fire red",
            "hoja verde" to "green leaf"
        )
        val vocabulary = words.mapIndexed { i, value -> value to i + 3 }.toMap()
        val lexicon = ExpertPromptLexicon(vocabulary, aliases)
        val cases = listOf(
            listOf("Red fire", "Blue ice", "Green leaf"),
            listOf("אש אדומה", "קרח כחול", "עלה ירוק"),
            listOf("Fuego rojo", "Hielo azul", "Hoja verde")
        )
        for (labels in cases) {
            val suggestions = verifiedExpertInspiration(labels) { lexicon.inspect(it) }
            assertEquals(listOf(labels[0], labels[2]), suggestions.map { it.value })
            assertTrue(suggestions.all { it.label == it.value })
            assertTrue(suggestions.all { lexicon.inspect(it.value).modelPrompt != null })
        }
    }

    @Test
    fun exactLocalizedPhrasesStillRequireEveryCanonicalModelWord() {
        val allWords = expertInspirationAliases.values.flatMap { it.split(' ') }.distinct()
        val lexicon = ExpertPromptLexicon(
            allWords.mapIndexed { i, value -> value to i + 3 }.toMap(),
            expertInspirationAliases
        )
        for ((phrase, canonical) in expertInspirationAliases) {
            assertEquals(canonical, lexicon.inspect(phrase).modelPrompt)
        }
        val limited = ExpertPromptLexicon(mapOf("green" to 3), expertInspirationAliases)
        assertEquals(null, limited.inspect("עלה ירוק").modelPrompt)
    }

    @Test
    fun regularSuggestionsAllCompileWithTheActualFreeTextShapeAndColorParser() {
        val cases = listOf(
            listOf(
                "Red arrow",
                "Blue diamond",
                "Green ring",
                "White cross",
                "Purple triangle",
                "Red dot"
            ),
            listOf("חץ אדום", "יהלום כחול", "טבעת ירוקה", "צלב לבן", "משולש סגול", "נקודה אדומה"),
            listOf(
                "Flecha roja",
                "Rombo azul",
                "Anillo verde",
                "Cruz blanca",
                "Triángulo morado",
                "Punto rojo"
            )
        )
        for (labels in cases) {
            assertEquals(labels, verifiedRegularInspiration(labels).map { it.value })
            assertTrue(verifiedRegularInspiration(labels).all { it.label == it.value })
        }
        assertTrue(verifiedRegularInspiration(listOf("סמן סגול דמוי זכוכית")).isEmpty())
        assertTrue(verifiedRegularInspiration(listOf("Red dragon")).isEmpty())
        assertTrue(verifiedRegularInspiration(listOf("Blue arrow")).isEmpty())
    }

    @Test
    fun missingDictionaryNeverProducesSuggestions() = runBlocking {
        assertTrue(verifiedExpertInspiration(emptyList()) { null }.isEmpty())
    }
}
