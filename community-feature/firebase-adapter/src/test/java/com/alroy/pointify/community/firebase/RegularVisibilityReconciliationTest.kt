package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RegularVisibilityReconciliationTest {
    private val incarnation = "1797724800:12345678"

    @Test
    fun sameExactSlotAndIncarnationAreUsedForHideAndRestore() {
        val hidden = regularVisibilityReconcileHint("1", "published", "hidden", incarnation)
        val restored = regularVisibilityReconcileHint("1", "hidden", "published", incarnation)
        assertEquals(CommittedRegularVisibility(1, incarnation), hidden)
        assertEquals(hidden, restored)
        assertEquals("regular/slots/1/reconcile", hidden?.path)
    }

    @Test
    fun draftNoopAndMalformedIdentityNeverCreateAWake() {
        assertNull(regularVisibilityReconcileHint("1", "draft", "hidden", incarnation))
        assertNull(regularVisibilityReconcileHint("1", "hidden", "draft", incarnation))
        assertNull(regularVisibilityReconcileHint("1", "hidden", "hidden", incarnation))
        assertNull(regularVisibilityReconcileHint("01", "published", "hidden", incarnation))
        assertNull(regularVisibilityReconcileHint("1", "published", "hidden", null))
        assertNull(regularVisibilityReconcileHint("1", "published", "hidden", "1:1000000000"))
    }
}
