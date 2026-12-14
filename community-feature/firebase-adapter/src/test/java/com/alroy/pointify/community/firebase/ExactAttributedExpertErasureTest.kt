package com.alroy.pointify.community.firebase

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExactAttributedExpertErasureTest {
    private val media = FirebaseSparkExactExpertCommit.Attributed(
        "a".repeat(64), Instant.parse("2026-12-14T16:00:00.123456Z"), "b".repeat(64),
    )

    @Test
    fun ambiguousFailureNeverIssuesSecondDelete() = runBlocking {
        val work = mutableListOf<Boolean>()
        val result = runExactAttributedErasure(media, readExact = { error("no further request allowed") }) {
            work.add(it.reviewedInRecentFeed)
            FirebaseSparkExactExpertCommit.CommitOutcome.Unknown
        }
        assertFalse(result)
        assertEquals(listOf(false), work)
    }

    @Test
    fun deniedMediaOnlyRequiresExactFreshVersionAndVerifiedAbsence() = runBlocking {
        val work = mutableListOf<Boolean>()
        var reads = 0
        val result = runExactAttributedErasure(media, readExact = {
            assertEquals(media.publicationId, it)
            if (reads++ == 0) FirebaseSparkExactExpertCommit.OwnerResult.Present(media)
            else FirebaseSparkExactExpertCommit.OwnerResult.Empty
        }) {
            work.add(it.reviewedInRecentFeed)
            assertEquals(media.updateTime, it.reviewedUpdateTime)
            if (work.size == 1) FirebaseSparkExactExpertCommit.CommitOutcome.Denied
            else FirebaseSparkExactExpertCommit.CommitOutcome.Acknowledged
        }
        assertTrue(result)
        assertEquals(listOf(false, true), work)
        assertEquals(2, reads)
    }

    @Test
    fun aChangedVersionNeverTriggersLinkedRemoval() = runBlocking {
        var calls = 0
        val result = runExactAttributedErasure(media, readExact = {
            FirebaseSparkExactExpertCommit.OwnerResult.Present(media.copy(updateTime = media.updateTime.plusNanos(1)))
        }) {
            calls++
            FirebaseSparkExactExpertCommit.CommitOutcome.Denied
        }
        assertFalse(result)
        assertEquals(1, calls)
    }
}
