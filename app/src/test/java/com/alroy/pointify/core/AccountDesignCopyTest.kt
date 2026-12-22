package com.alroy.pointify.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountDesignCopyTest {
    private val source = SavedPointer("source", "Same name", PointerDesign())
    private val copy = source.copy(id = "allocated")

    @Test
    fun exactRecordedCopyIgnoresSameNameAndCollidingSourceId() {
        val state = StudioState(saved = listOf(source, copy), accountDesignCopies = mapOf("scope" to "allocated|"))
        assertEquals(copy, state.verifiedAccountCopy("scope", source))
        assertNull(state.verifiedAccountCopy("other account", source))
        assertNull(state.copy(accountDesignCopies = emptyMap()).verifiedAccountCopy("scope", source))
    }

    @Test
    fun missingOrEditedDeviceCopyIsNotEligible() {
        val state = StudioState(saved = listOf(copy), accountDesignCopies = mapOf("scope" to "allocated|"))
        assertNull(state.copy(saved = emptyList()).verifiedAccountCopy("scope", source))
        val edited = copy.copy(design = copy.design.copy(opacity = 0.5f))
        assertNull(state.copy(saved = listOf(edited)).verifiedAccountCopy("scope", source))
    }

    @Test
    fun replacedImageDoesNotInheritPriorCopyProvenance() {
        val originalId = "11111111-1111-1111-1111-111111111111"
        val priorId = "22222222-2222-2222-2222-222222222222"
        val localId = "33333333-3333-3333-3333-333333333333"
        val fromAccount = source.copy(design = source.design.copy(imageId = originalId).validated())
        val replaced = copy.copy(design = fromAccount.design.copy(imageId = localId))
        val state = StudioState(saved = listOf(replaced), accountDesignCopies = mapOf("scope" to "allocated|$priorId"))
        assertNull(state.verifiedAccountCopy("scope", fromAccount))
    }
}
