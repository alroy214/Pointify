package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer
import org.junit.Assert.assertEquals
import org.junit.Test

class MintFrameObservationTest {
    private val mint = CommunityPointer(
        "ClassicArrow", 0xff222b30.toInt(), 0xff86c8ab.toInt(), 34.0, 2.4f.toDouble(), 1.0,
        0.18f.toDouble(), 0.10f.toDouble(),
    )
    private val draft = MintFrameSlot(4, "draft", mint, 1797865000L, 100, null, null)
    private val published = draft.copy(status = "published", publishedSeconds = 1797865010L, publishedNanos = 200)

    @Test fun returnsOnlyExactSlotIncarnationAndServerStatus() {
        assertEquals(MintFrameObservation.Found(4, "draft", 1797865000L, 100, null, null),
            classifyApprovedMintFrame(listOf(draft)))
        assertEquals(MintFrameObservation.Found(4, "published", 1797865000L, 100, 1797865010L, 200),
            classifyApprovedMintFrame(listOf(published)))
        assertEquals(MintFrameObservation.NotObserved,
            classifyApprovedMintFrame(listOf(draft.copy(pointer = mint.copy(outline = 0xff86c8aa.toInt())))))
    }

    @Test fun rejectsAmbiguousAndStaleOrIncompleteEvidence() {
        for (rows in listOf(
            listOf(draft, published), listOf(draft, published.copy(slot = 5)),
            listOf(draft.copy(status = "published")), listOf(published.copy(publishedNanos = null)),
            listOf(published.copy(publishedSeconds = draft.createdSeconds - 1)),
            listOf(published.copy(slot = 11)),
        )) {
            assertEquals(MintFrameObservation.Unproven, classifyApprovedMintFrame(rows))
        }
    }
}
