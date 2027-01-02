package com.alroy.pointify.community.firebase

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    fun visibleListenersConflateExternalDuplicatesAndBothDetachOnCancellation() = runBlocking {
        withTimeout(5_000L) {
            val ready = CompletableDeferred<Unit>()
            lateinit var count: (Int) -> Unit
            lateinit var selected: (Boolean) -> Unit
            var detached = 0
            val received = Channel<ExpertImageStarState>(Channel.UNLIMITED)
            val hints = expertStarInvalidationHints(
                attachCount = { changed, _ ->
                    count = changed
                    val remove: () -> Unit = { detached++ }
                    remove
                },
                attachSelected = { changed, _ ->
                    selected = changed
                    ready.complete(Unit)
                    val remove: () -> Unit = { detached++ }
                    remove
                }
            )
            val job = launch { hints.collect { received.send(it) } }
            ready.await()
            count(2)
            selected(true)
            assertEquals(ExpertImageStarState(2, true), received.receive())
            count(2)
            selected(true)
            count(3)
            assertEquals(ExpertImageStarState(3, true), received.receive())
            job.cancelAndJoin()
            assertEquals(2, detached)
            count(4)
            assertTrue(received.tryReceive().isFailure)
        }
    }

    @Test
    fun readPreservesStateAndInvalidCountsAreRejected() {
        assertEquals(ExpertImageStarState(4, true), expertImageStarTransition(4, true, null))
        assertTrue(runCatching { expertImageStarTransition(0, true, false) }.isFailure)
        assertTrue(runCatching { expertImageStarTransition(Int.MAX_VALUE, false, true) }.isFailure)
    }
}
