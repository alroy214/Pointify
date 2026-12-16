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
    fun onlyDeliberateNameChangesExistingRecord() {
        assertEquals("חדש", expertLocalName("  חדש ", "הצעה", "סמן").forExisting("קיים"))
        assertEquals("קיים", expertLocalName("   ", "הצעה", "סמן").forExisting("קיים"))
    }

    @Test
    fun userNameWinsOrSuggestionBeatsFallbackAndSafeCapApplies() {
        assertEquals("הסמן שלי", expertLocalName(" הסמן  שלי ", "חתול קטן", "סמן מומחה").forNew)
        assertEquals("חתול קטן", expertLocalName("   ", "חתול קטן", "סמן מומחה").forNew)
        assertEquals("סמן מומחה", expertLocalName("", null, "סמן מומחה").forNew)
        val name =
            expertLocalName(
                "á".repeat(PointerLimits.MAX_NAME_LENGTH + 1),
                null,
                "Expert cursor"
            ).forNew
        assertTrue(name.length <= PointerLimits.MAX_NAME_LENGTH)
    }
}
