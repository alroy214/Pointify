package com.alroy.pointify.community.firebase

import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertExactDispatchTest {
    private val pinned = "4".repeat(64)
    private val other = "5".repeat(64)
    private val submitted = ExpertRecipeJob(pinned, "submitted", null)

    @Test
    fun matchingReceiptDispatchesOnceAndReadsSameJob() = runBlocking<Unit> {
        val calls = mutableListOf<String>()
        val ready = ExpertRecipeJob(pinned, "ready_for_review", null)
        val actual = refreshPinnedExpertReceipt(pinned, submitted, { calls += "post:$it" }) {
            calls += "read"
            ready
        }
        assertEquals(ready, actual)
        assertEquals(listOf("post:$pinned", "read"), calls)
    }

    @Test
    fun missingRouteOrStaleResponseNeverFallsBack() = runBlocking<Unit> {
        for (code in listOf(302, 404, 412)) {
            var attempts = 0
            val error = runCatching {
                refreshPinnedExpertReceipt(pinned, submitted, {
                    attempts++
                    throw ExpertExactDispatchRejected(code)
                }) { error("Definitive rejection must terminate") }
            }.exceptionOrNull()
            assertTrue(error is ExpertExactDispatchRejected)
            assertEquals(code, (error as ExpertExactDispatchRejected).httpCode)
            assertEquals(1, attempts)
        }
    }

    @Test
    fun ambiguousSocketTimeoutReadsButNeverPostsAgain() = runBlocking<Unit> {
        var attempts = 0
        val queued = ExpertRecipeJob(pinned, "queued", null)
        assertEquals(queued, refreshPinnedExpertReceipt(pinned, submitted, {
            attempts++
            throw SocketTimeoutException()
        }) { queued })
        assertEquals(1, attempts)
    }

    @Test
    fun slotReplacementStopsBeforePostOrAfterOnePost() = runBlocking<Unit> {
        var attempts = 0
        val replacement = ExpertRecipeJob(other, "submitted", null)
        val replacedBefore = runCatching {
            refreshPinnedExpertReceipt(pinned, replacement, { attempts++ }) { replacement }
        }
        assertTrue(replacedBefore.isFailure)
        assertEquals(0, attempts)
        val replacedAfter = runCatching {
            refreshPinnedExpertReceipt(pinned, submitted, { attempts++ }) { replacement }
        }
        assertTrue(replacedAfter.isFailure)
        assertEquals(1, attempts)
    }
}
