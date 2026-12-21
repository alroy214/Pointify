package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnerMintAggregateTest {
    private val mint = CommunityPointer("ClassicArrow", 0xff222b30.toInt(), 0xff86c8ab.toInt(),
        34.0, 2.4, 1.0, 0.18, 0.10)
    private fun row(slot: Int, status: String, pointer: CommunityPointer = mint) =
        MintFrameSlot(slot, status, pointer, 1, 0, null, null)

    @Test fun distinguishesExactAndNearWithoutExposingIndividualRows() {
        assertEquals("exact=1,1,0,0;near=1,0,1,0;mask=21", summarizeApprovedMintFrame(listOf(
            row(1, "draft"), row(2, "published"),
            row(3, "draft", mint.copy(size = 35.0, x = 0.20)),
            row(4, "hidden", mint.copy(shape = "Arrow")),
            row(5, "published", mint.copy(shape = "Diamond", fill = -1, outline = -16777216)),
        )))
    }

    @Test fun exactPublishedCandidateStillRequiresIndependentWitnessButNearDoesNotForceADuplicate() {
        val exact = MintFrameObservation.Found(1, "published", 1, 0, 2, 0)
        assertFalse(requiresOwnerRecipeConflict(exact, hasNearMatch = true))
        assertTrue(requiresOwnerRecipeConflict(MintFrameObservation.NotObserved, hasNearMatch = true))
        assertTrue(requiresOwnerRecipeConflict(MintFrameObservation.Unproven, hasNearMatch = false))
        assertFalse(requiresOwnerRecipeConflict(MintFrameObservation.NotObserved, hasNearMatch = false))
    }

    @Test fun allThreeOrdinaryEditorValuesRoundTripExactlyAndRoundedNearValuesDoNot() {
        val samples = listOf(
            Triple(ApprovedOwnerRecipe.MINT, 18f, 10f),
            Triple(ApprovedOwnerRecipe.AMBER, 50f, 50f),
            Triple(ApprovedOwnerRecipe.IVORY, 16f, 12f),
        )
        for ((recipe, xPercent, yPercent) in samples) {
            val saved = CommunityPointer(recipe.shape, recipe.fill, recipe.outline,
                recipe.size.toDouble(), recipe.stroke.toDouble(), 1.0,
                (xPercent / 100f).toDouble(), (yPercent / 100f).toDouble())
            assertTrue(recipe.matches(saved))
            val roundedLikeExact = saved.copy(stroke = saved.stroke + 0.004)
            assertFalse(recipe.matches(roundedLikeExact))
            assertTrue(recipe.suspicious(roundedLikeExact))
            assertEquals("exact=0,1,0,0;near=1,0,0,0;mask=4", summarizeApprovedMintFrame(listOf(
                row(1, "published", saved), row(2, "draft", roundedLikeExact),
            ), recipe))
        }
    }

    @Test fun onlyOnePublishedSizeOrStrokeNeighborCanProceedToOrdinaryPublish() {
        val near = row(1, "published", mint.copy(stroke = 2.404)).copy(publishedSeconds = 2, publishedNanos = 0)
        val recipe = ApprovedOwnerRecipe.MINT
        assertTrue(singlePublishedGeometryNeighbor(listOf(near), recipe))
        assertFalse(singlePublishedGeometryNeighbor(listOf(near.copy(status = "draft")), recipe))
        assertFalse(singlePublishedGeometryNeighbor(listOf(near.copy(pointer = near.pointer.copy(x = .21))), recipe))
        assertFalse(singlePublishedGeometryNeighbor(listOf(near, near.copy(slot = 2)), recipe))
        assertFalse(singlePublishedGeometryNeighbor(listOf(near, row(2, "draft")), recipe))
        assertFalse(singlePublishedGeometryNeighbor(listOf(near.copy(publishedSeconds = null)), recipe))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnknownStatus() {
        summarizeApprovedMintFrame(listOf(row(1, "unexpected")))
    }
}
