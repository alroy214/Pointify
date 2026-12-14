package com.alroy.pointify.community.firebase

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeSparkTerminalReservationTest {
    private val checkpoint = NativeSparkAuthCheckpoint("a".repeat(64), "fixture", 10L, NativeSparkAuthPhase.Ready)
    private val fullProof = NativeSparkTerminalProof(
        checkpoint.receipt, checkpoint.uid, checkpoint.createdAtMillis, NativeSparkErasureScope.entries.toSet(),
    )

    @Test
    fun freshNetworkObservationRunsAfterReservation() = runBlocking {
        val events = mutableListOf<String>()
        assertTrue(reserveAndRecheckNativeSparkAuth(checkpoint, reserve = {
            assertEquals(checkpoint, it)
            events += "reserve"
            true
        }, readFresh = {
            assertEquals(checkpoint.receipt, it)
            events += "network read"
            fullProof
        }))
        assertEquals(listOf("reserve", "network read"), events)
    }

    @Test
    fun postReservationResidueOrGenerationChangeCannotDispatch() = runBlocking {
        val failures = listOf(
            null,
            fullProof.copy(createdAtMillis = 11L),
            fullProof.copy(independentlyAbsent = fullProof.independentlyAbsent - NativeSparkErasureScope.QuotaAndJobs),
        )
        for (failure in failures) {
            assertFalse(reserveAndRecheckNativeSparkAuth(checkpoint, reserve = { true }, readFresh = { failure }))
        }
    }

    @Test
    fun lostReservationDoesNotAttemptFreshPermitOrDispatch() = runBlocking {
        assertFalse(reserveAndRecheckNativeSparkAuth(
            checkpoint,
            reserve = { false },
            readFresh = { error("a lost reservation must stop execution") },
        ))
    }
}
