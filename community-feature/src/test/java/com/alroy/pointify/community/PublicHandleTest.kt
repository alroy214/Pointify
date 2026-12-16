package com.alroy.pointify.community

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicHandleTest {
    @Test fun onlyGeneratedVocabularyIsAccepted() {
        assertEquals("@cosmic_otter_0042", publicHandle("cosmic_otter_0042"))
        for (value in listOf(null, "", "Real Name", "person@example.com", "pointy", "user_123",
            "cosmic_otter_42", "cosmic_unknown_0042", "unknown_otter_0042", "cosmic_otter_00421")) {
            assertEquals("", publicHandle(value))
        }
        repeat(500) { assertTrue(validHandle(generateCommunityHandle())) }
    }

    @Test fun publicationLabelsAreSlotDerived() {
        assertEquals("Pointer 1", publicDesignTitle(1))
        assertEquals("Pointer 10", publicDesignTitle(10))
    }

    @Test fun onlyTurnsTheExistingPublicAliasIntoAReadableDescription() {
        assertEquals("Nova Owl", publicCreatorDescription("@nova_owl_2514"))
        assertEquals("Nova Owl", publicCreatorDescription("nova_owl_2514"))
        assertEquals("Public creator", publicCreatorDescription("Public creator"))
        assertEquals("", publicCreatorDescription("@unrecognized"))
        assertEquals("", publicCreatorDescription(null))
        assertEquals("", publicCreatorDescription("  "))
        assertEquals("", publicCreatorDescription(" @ "))
    }
}
