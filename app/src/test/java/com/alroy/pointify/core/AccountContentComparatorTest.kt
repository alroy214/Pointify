package com.alroy.pointify.core

import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

class AccountContentComparatorTest {
    private val id = UUID.randomUUID().toString()
    private val other = UUID.randomUUID().toString()
    private val sourceBytes = byteArrayOf(1, 2, 3)
    private val source = SavedPointer("source", "Cursor", PointerDesign(imageId = id))
    private val local = source.copy(id = "local", design = source.design.copy(imageId = other))

    private fun status(
        state: StudioState,
        bytes: Map<String, ByteArray> = mapOf(other to sourceBytes),
        archive: Map<String, ByteArray> = mapOf(id to sourceBytes),
        normalizer: (ByteArray) -> ByteArray = { it }
    ) = AccountContentComparator(
        archive,
        bytes::getValue,
        normalizer
    ).presence(state, "key", source)

    @Test
    fun uniqueExactIsNotMissingButDifferentImageIsChanged() {
        val state = StudioState(saved = listOf(local))
        assertEquals(AccountContentPresence.Identical, status(state))
        assertEquals(
            AccountContentPresence.Changed,
            status(state, mapOf(other to byteArrayOf(4, 5)))
        )
        assertEquals(AccountContentPresence.Missing, status(StudioState()))
        // Different encoded bytes may normalize to the same restored content.
        assertEquals(
            AccountContentPresence.Identical,
            status(state, mapOf(other to byteArrayOf(1, 2, 3, 4)), normalizer = { it.copyOf(3) })
        )
    }

    @Test
    fun missingReadAndAmbiguousMatchesAreNeverAbsence() {
        assertEquals(
            AccountContentPresence.Unknown,
            status(StudioState(saved = listOf(local)), emptyMap())
        )
        assertEquals(AccountContentPresence.Unknown, status(StudioState(), archive = emptyMap()))
        assertEquals(
            AccountContentPresence.Identical,
            status(StudioState(saved = listOf(local, local.copy(id = "duplicate"))))
        )
        // One actual exact match proves presence even if another plausible image is unreadable.
        val unreadable = local.copy(id = "unreadable", design = local.design.copy(imageId = id))
        assertEquals(
            AccountContentPresence.Identical,
            status(StudioState(saved = listOf(local, unreadable)))
        )
        // But no account provenance is inferred from those matches.
        assertEquals(null, StudioState(saved = listOf(local, unreadable)).linkedAccountCopy("key"))
        assertEquals(
            AccountContentPresence.Unknown,
            status(StudioState(accountDesignCopies = mapOf("key" to "gone|")))
        )
    }

    @Test
    fun changedLinkedPayloadAndUnlinkedRecipeChangesRemainSeparateFromProvenance() {
        val state =
            StudioState(saved = listOf(local), accountDesignCopies = mapOf("key" to "local|$other"))
        assertEquals(AccountContentPresence.Identical, status(state))
        assertEquals(AccountContentPresence.Changed, status(state, mapOf(other to byteArrayOf(9))))
        assertEquals(
            AccountContentPresence.Changed,
            status(StudioState(saved = listOf(local.copy(design = local.design.copy(fill = 1)))))
        )
        assertEquals(local, state.linkedAccountCopy("key"))
        assertEquals(null, StudioState(saved = listOf(local)).linkedAccountCopy("key"))
    }

    @Test
    fun expertProofRequiresBothActualRasterHashesEvenWhenDecodedContentMatches() {
        val sha = MessageDigest.getInstance("SHA-256").digest(sourceBytes)
            .joinToString("") { "%02x".format(it) }
        val recipe = RetainedExpertRecipe(id, sha, 19L, listOf(3L) + List(11) { 0L })
        val expert = source.copy(design = source.design.copy(expertRecipe = recipe))
        val linked = local.copy(
            design = local.design.copy(expertRecipe = recipe.copy(imageId = other))
        )
        val state = StudioState(saved = listOf(linked))
        fun proof(bytes: ByteArray) = AccountContentComparator(
            mapOf(id to sourceBytes),
            { bytes },
            { sourceBytes }
        ).presence(state, "key", expert)
        assertEquals(AccountContentPresence.Identical, proof(sourceBytes))
        assertEquals(AccountContentPresence.Unknown, proof(byteArrayOf(9)))
    }

    @Test
    fun staleLinkedCopyNeverReturnsIdempotentDownloadSuccess() {
        val state = StudioState(
            saved = listOf(local),
            accountDesignCopies = mapOf("key" to "local|$other")
        )
        val original = state.copy()
        fun alreadyPresent(bytes: Map<String, ByteArray>, current: StudioState = state): Boolean =
            AccountContentComparator(mapOf(id to sourceBytes), bytes::getValue, { it })
                .linkedCopyAlreadyPresent(current, "key", source)

        assertEquals(true, alreadyPresent(mapOf(other to sourceBytes)))
        assertEquals(false, alreadyPresent(mapOf(other to byteArrayOf(9))))
        assertEquals(false, alreadyPresent(emptyMap()))
        assertEquals(
            false,
            alreadyPresent(mapOf(other to sourceBytes), StudioState(saved = listOf(local)))
        )
        assertEquals(original, state)
    }
}
