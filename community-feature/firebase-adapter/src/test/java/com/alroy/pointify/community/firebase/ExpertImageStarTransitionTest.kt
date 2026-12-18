package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertImageStarTransitionTest {
    @Test
    fun explicitStarThenUnstarChangesOnlyOneVoteAndRetriesAreIdempotent() {
        assertEquals(ExpertImageStarState(5, true), expertImageStarTransition(4, false, true))
        assertEquals(ExpertImageStarState(5, true), expertImageStarTransition(5, true, true))
        assertEquals(ExpertImageStarState(4, false), expertImageStarTransition(5, true, false))
        assertEquals(ExpertImageStarState(4, false), expertImageStarTransition(4, false, false))
    }

    @Test
    fun readPreservesStateAndInvalidCountsAreRejected() {
        assertEquals(ExpertImageStarState(4, true), expertImageStarTransition(4, true, null))
        assertTrue(runCatching { expertImageStarTransition(0, true, false) }.isFailure)
        assertTrue(runCatching { expertImageStarTransition(Int.MAX_VALUE, false, true) }.isFailure)
    }
}
