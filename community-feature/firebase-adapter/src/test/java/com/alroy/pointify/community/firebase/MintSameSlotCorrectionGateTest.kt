package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MintSameSlotCorrectionGateTest {
    private val mint = CommunityPointer("ClassicArrow", 0xff222b30.toInt(), 0xff86c8ab.toInt(),
        34.0, 2.4, 1.0, 0.18, 0.10)
    private val near = mint.copy(stroke = 2.404)
    private val row = MintFrameSlot(2, "published", near, 1, 0, 2, 0)
    private val title = MintSameSlotCorrectionGate.PublicTitle("Mint Frame", "a".repeat(64), near)
    private val bound = MintSameSlotCorrectionGate.CurrentOwnerBinding(
        title.stableId, 2, "1:0", "2026-12-21T14:58:27.123456Z", true,
    )

    @Test fun requiresMatchingExactPublicTitleAndCurrentSlotBinding() {
        assertEquals(
            MintSameSlotCorrectionGate.UpdateFence(2, bound.incarnation, bound.revision, title.stableId),
            MintSameSlotCorrectionGate.approve(listOf(row), title, bound),
        )
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), null, bound))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), title.copy(title = "Design #2"), bound))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), title.copy(pointer = mint), bound))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), title, null))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), title, bound.copy(updatable = false)))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), title, bound.copy(slot = 3)))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), title, bound.copy(incarnation = "2:0")))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), title, bound.copy(stableId = "c".repeat(64))))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row), title, bound.copy(revision = "pending")))
    }

    @Test fun neverTreatsExistingExactHiddenOrMultipleRelatedWorksAsReplaceable() {
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row, row.copy(slot = 3)), title, bound))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row, row.copy(slot = 3, pointer = mint)), title, bound))
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row.copy(status = "hidden")), title, bound))
        val drift = near.copy(x = 0.21)
        assertNull(MintSameSlotCorrectionGate.approve(listOf(row.copy(pointer = drift)), title.copy(pointer = drift), bound))
    }
}
