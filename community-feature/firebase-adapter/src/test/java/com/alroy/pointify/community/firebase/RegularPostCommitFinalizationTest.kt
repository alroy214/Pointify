package com.alroy.pointify.community.firebase

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularPostCommitFinalizationTest {
    private val published = CommittedRegularPublication(10, "a".repeat(64))

    @Test
    fun noRequestWhenOffOrFirestoreDidNotCommit() = runBlocking {
        var committed = 0
        var requests = 0
        commitRegularWithFinalization(this, "fixture", null) {
            committed++
            published
        }
        val failed = runCatching {
            commitRegularWithFinalization(this, "fixture", { _, _ ->
                requests++
                RegularFinalizationResult.READY
            }) { throw IllegalStateException("commit failed") }
        }
        assertTrue(failed.isFailure)
        assertEquals(1, committed)
        assertEquals(0, requests)
    }

    @Test
    fun committedSuccessReturnsWhileRendererRunsAndSubmitsExactNonceOnce() = runBlocking {
        val calls = mutableListOf<Pair<CommittedRegularPublication, String>>()
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        commitRegularWithFinalization(this, "owner-fixture", { command, uid ->
            calls += command to uid
            entered.complete(Unit)
            finish.await()
            RegularFinalizationResult.READY
        }) { published }
        entered.await()
        assertEquals(listOf(published to "owner-fixture"), calls)
        assertEquals("regular/slots/10/finalize", published.finalizationPath())
        val json = published.finalizationBody()
        assertEquals(1, json.length())
        assertEquals(published.candidateNonce, json.getString("candidateNonce"))
        finish.complete(Unit)
    }

    @Test
    fun networkRetryDoesNotInventAnotherNonceAndTerminalFailureStops() = runBlocking {
        val commands = mutableListOf<CommittedRegularPublication>()
        var retries = 0
        finalizeRegularAfterCommit(published, "fixture", { next, owner ->
            assertEquals("fixture", owner)
            commands += next
            if (commands.size == 1) throw IOException("synthetic lost reply")
            RegularFinalizationResult.STOP
        }, pause = { retries++ })
        assertEquals(listOf(published, published), commands)
        assertEquals(1, retries)
    }
}
