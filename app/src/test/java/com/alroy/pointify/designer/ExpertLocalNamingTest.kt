package com.alroy.pointify.designer

import com.alroy.pointify.core.PointerLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertLocalNamingTest {
    @Test
    fun suggestionKeepsUpToThreeOriginalHumanWords() {
        assertEquals("חתול", expertPromptNameHint("חתול"))
        assertEquals("gato azul", expertPromptNameHint("  gato   azul  "))
        assertEquals("חתול כחול קטן", expertPromptNameHint("  חתול\t  כחול  קטן ומנצנץ  "))
        assertEquals(
            "ratón rápido español",
            expertPromptNameHint("ratón, rápido español! con brillo")
        )
        assertNull(expertPromptNameHint("  ... "))
    }

    @Test
    fun userNameWinsOrSuggestionBeatsFallbackAndSafeCapApplies() {
        assertEquals("הסמן שלי", expertLocalName(" הסמן  שלי ", "חתול קטן", "סמן מומחה"))
        assertEquals("חתול קטן", expertLocalName("   ", "חתול קטן", "סמן מומחה"))
        assertEquals("סמן מומחה", expertLocalName("", null, "סמן מומחה"))
        val name =
            expertLocalName("á".repeat(PointerLimits.MAX_NAME_LENGTH + 1), null, "Expert cursor")
        assertTrue(name.length <= PointerLimits.MAX_NAME_LENGTH)
    }
}
