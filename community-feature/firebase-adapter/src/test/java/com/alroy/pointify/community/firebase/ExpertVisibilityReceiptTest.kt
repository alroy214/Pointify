package com.alroy.pointify.community.firebase

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertVisibilityReceiptTest {
    @Test
    fun exactVisibilityReceiptBindsOwnerAndImmutableJob() {
        val owner = expertVisibilityHash("synthetic-owner")
        val job = "a".repeat(64)
        val publication = expertVisibilityHash("$owner-$job")
        assertTrue(matchesExpertVisibilityReceipt(owner, job, publication))
        assertFalse(matchesExpertVisibilityReceipt(expertVisibilityHash("other"), job, publication))
        assertFalse(matchesExpertVisibilityReceipt(owner, "b".repeat(64), publication))
        assertFalse(matchesExpertVisibilityReceipt(owner, job, "b".repeat(64)))
        assertFalse(matchesExpertVisibilityReceipt(owner, "", publication))
    }
}
