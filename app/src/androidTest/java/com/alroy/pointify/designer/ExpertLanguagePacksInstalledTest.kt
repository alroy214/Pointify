package com.alroy.pointify.designer

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertLanguagePacksInstalledTest {
    @Test
    fun readsPackagedAssetsAndExpandsTheHebrewCursorSuggestion() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val aliases = ExpertLanguagePacks.read(context.assets)
        val vocabulary = listOf("pointer", "rounded", "and", "cute", "blue", "dragon", "horse")
            .mapIndexed { index, word -> word to index + 3 }.toMap()
        val lexicon = ExpertPromptLexicon(vocabulary, aliases)

        val suggestion = lexicon.inspect("סמן מעוגל וחמוד")
        assertEquals("pointer rounded and cute", suggestion.modelPrompt)
        assertEquals(
            listOf("סמן", "מעוגל", "וחמוד"),
            suggestion.words.map(ExpertPromptWord::display)
        )
        assertTrue(suggestion.words.all(ExpertPromptWord::supported))
        assertEquals("horse", aliases["סוס"])
        assertEquals(lexicon.inspect("horse").modelPrompt, lexicon.inspect("סוס").modelPrompt)
        assertTrue(lexicon.inspect("סוס").words.single().supported)
        assertEquals("blue dragon", lexicon.inspect("dragón azul").modelPrompt)
        assertNull(lexicon.inspect("סמן blorp").modelPrompt)
    }

    @Test
    fun readsNewVisualTermsFromBothPackagedLanguages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val aliases = ExpertLanguagePacks.read(context.assets)
        val vocabulary = listOf(
            "front-view",
            "three-quarter-view",
            "iron",
            "horse",
            "turtle",
            "copper-colored"
        )
            .mapIndexed { index, word -> word to index + 3 }.toMap()
        val lexicon = ExpertPromptLexicon(vocabulary, aliases)
        val examples = listOf(
            Triple("מבט מקדימה", "vista frontal", "front-view"),
            Triple("מבט משלושה רבעים", "vista de tres cuartos", "three-quarter-view"),
            Triple("ברזל", "hierro", "iron"),
            Triple("סוס", "caballo", "horse"),
            Triple("צב", "tortuga", "turtle"),
            Triple("בצבע נחושת", "de color cobre", "copper-colored")
        )
        for ((hebrew, spanish, expected) in examples) {
            assertEquals(expected, lexicon.inspect(hebrew).modelPrompt)
            assertEquals(expected, lexicon.inspect(spanish).modelPrompt)
        }
        assertNull(lexicon.inspect("צב blorp").modelPrompt)
    }

    @Test
    fun addsReviewedDbnaryAliasesWithoutChangingTheBasePack() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val aliases = ExpertLanguagePacks.read(assets)
        val vocabulary = listOf("crocodile", "scissors", "horse")
            .mapIndexed { index, word -> word to index + 3 }.toMap()
        val lexicon = ExpertPromptLexicon(vocabulary, aliases)

        assertEquals("crocodile", lexicon.inspect("תנין").modelPrompt)
        assertEquals("crocodile", lexicon.inspect("cocodrilo").modelPrompt)
        assertEquals("scissors", lexicon.inspect("מספריים").modelPrompt)
        assertEquals("scissors", lexicon.inspect("tijeras").modelPrompt)
        assertEquals("horse", lexicon.inspect("סוס").modelPrompt)
        assertNull(lexicon.inspect("תנין blorp").modelPrompt)
    }
}
