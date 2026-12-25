package com.alroy.pointify.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountDesignCopyTest {
    private val source = SavedPointer("source", "Same name", PointerDesign().validated())
    private val copy = source.copy(id = "allocated")
    private val state = StudioState(
        saved = listOf(source, copy),
        accountDesignCopies = mapOf("scope" to "allocated|")
    )

    @Test
    fun recordedCopyIgnoresSameNameAndCollidingSourceId() {
        assertEquals(copy, state.verifiedAccountCopy("scope", source))
        assertNull(state.linkedAccountCopy("other account"))
        assertNull(state.copy(accountDesignCopies = emptyMap()).linkedAccountCopy("scope"))
    }

    @Test
    fun editedCopyRetainsBackupIdentityWithoutClaimingExactContent() {
        assertNull(state.copy(saved = emptyList()).linkedAccountCopy("scope"))
        val edited = copy.copy(design = copy.design.copy(opacity = 0.5f))
        val editedState = state.copy(saved = listOf(source, edited))
        assertEquals(edited, editedState.linkedAccountCopy("scope"))
        assertNull(editedState.verifiedAccountCopy("scope", source))
    }

    @Test
    fun losslessReencodingKeepsLinkedRecipeButDifferentOriginalDoesNot() {
        val sourceId = "11111111-1111-1111-1111-111111111111"
        val localId = "22222222-2222-2222-2222-222222222222"
        val recipe = RetainedExpertRecipe(
            sourceId,
            "a".repeat(64),
            42L,
            listOf(3L) + List(11) { 0L }
        )
        val fromAccount = source.copy(
            design = PointerDesign(imageId = sourceId, expertRecipe = recipe)
        )
        val rebound = recipe.copy(imageId = localId, rasterSha256 = "b".repeat(64))
        val local = copy.copy(design = PointerDesign(imageId = localId, expertRecipe = rebound))
        val copied = StudioState(
            saved = listOf(local),
            accountDesignCopies = mapOf("scope" to "allocated|$localId")
        )
        assertEquals(local, copied.verifiedAccountCopy("scope", fromAccount))
        val different = rebound.copy(originalRasterSha256 = "c".repeat(64))
        val changedLocal = local.copy(design = local.design.copy(expertRecipe = different))
        val changed = copied.copy(saved = listOf(changedLocal))
        assertNull(changed.verifiedAccountCopy("scope", fromAccount))
    }

    @Test
    fun replacedImageDoesNotClaimOriginalExactContent() {
        val sourceId = "11111111-1111-1111-1111-111111111111"
        val priorId = "22222222-2222-2222-2222-222222222222"
        val localId = "33333333-3333-3333-3333-333333333333"
        val fromAccount = source.copy(design = source.design.copy(imageId = sourceId).validated())
        val replaced = copy.copy(design = fromAccount.design.copy(imageId = localId))
        val replacedState = StudioState(
            saved = listOf(replaced),
            accountDesignCopies = mapOf("scope" to "allocated|$priorId")
        )
        assertEquals(replaced, replacedState.linkedAccountCopy("scope"))
        assertNull(replacedState.verifiedAccountCopy("scope", fromAccount))
    }
}
