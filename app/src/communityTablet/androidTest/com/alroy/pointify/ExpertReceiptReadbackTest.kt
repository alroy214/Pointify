package com.alroy.pointify

import com.alroy.pointify.community.firebase.ExpertRecipeJob
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ExpertReceiptReadbackTest {
    @Test
    fun successDoesNotReadStatus() = runBlocking {
        val result = confirmOrReadExactExpertReceipt("job", { "public" }) {
            error("A valid confirmation must not make another request")
        }
        assertEquals("public", result)
    }

    @Test
    fun lostResponseReadsSameJobWithoutReplayingPublish() = runBlocking {
        for (status in listOf("published", "hidden")) {
            var writes = 0
            var reads = 0
            val result = confirmOrReadExactExpertReceipt("job", {
                writes++
                throw IOException()
            }) {
                reads++
                ExpertRecipeJob("job", status, "public")
            }
            assertEquals("public", result)
            assertEquals(1, writes)
            assertEquals(1, reads)
        }
    }

    @Test
    fun ambiguousReadDoesNotInventAReceipt() = runBlocking {
        val failure = IOException()
        val candidates = listOf(
            ExpertRecipeJob("another-job", "published", "other"),
            ExpertRecipeJob("job", "ready_for_review", null),
            ExpertRecipeJob("job", "published", null)
        )
        for (candidate in candidates) {
            val result = runCatching {
                confirmOrReadExactExpertReceipt("job", { throw failure }) { candidate }
            }
            assertSame(failure, result.exceptionOrNull())
        }
    }

    @Test
    fun cancellationDoesNotTurnIntoANetworkRead() = runBlocking {
        val cancelled = CancellationException()
        val result = runCatching {
            confirmOrReadExactExpertReceipt("job", { throw cancelled }) {
                error("Cancelled confirmation must not make another request")
            }
        }
        assertSame(cancelled, result.exceptionOrNull())
    }
}
