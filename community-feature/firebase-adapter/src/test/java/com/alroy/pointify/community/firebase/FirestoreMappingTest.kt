package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FirestoreMappingTest {
    @Test fun rejectsInjectedPaths() {
        assertEquals("alice_1", pathSegment("alice_1"))
        for (value in listOf("", " ", "/", "alice/1", ".", "..", "a".repeat(257))) {
            assertThrows(IllegalArgumentException::class.java) { pathSegment(value) }
        }
    }

    @Test fun rejectsInvalidRatings() {
        assertEquals(0, checkedRating(0))
        assertEquals(Int.MAX_VALUE, checkedRating(Int.MAX_VALUE.toLong()))
        for (value in listOf(null, -1L, Int.MAX_VALUE.toLong() + 1)) {
            assertThrows(IllegalArgumentException::class.java) { checkedRating(value) }
        }
    }
}
