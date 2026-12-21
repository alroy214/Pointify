package com.alroy.pointify.community.firebase

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RegularPostCommitFinalizationTest {
    private val published = CommittedRegularPublication(10, "a".repeat(64))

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
