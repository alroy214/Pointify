package com.alroy.pointify.core

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class OperationRecoveryTest {
    @Test
    fun returnsSuccessfulResult() {
        assertEquals("success", recoverOperation(onFailure = { "failure" }) { "success" })
    }

    @Test
    fun reportsPlatformFailure() {
        val error = IllegalStateException("platform failure")
        val result = recoverOperation(onFailure = { it }) { throw error }
        assertSame(error, result)
    }

    @Test
    fun ordinaryCancellationIsRethrown() {
        val cancellation = CancellationException("cancel")
        try {
            recoverOperation<Unit>(onFailure = { fail("Cancellation must propagate") }) {
                throw cancellation
            }
            fail("Expected cancellation")
        } catch (error: CancellationException) {
            assertSame(cancellation, error)
        }
    }

    @Test
    fun rollbackAndBootCanReportCancellation() {
        val cancellation = CancellationException("rollback")
        val result = recoverOperation(propagateCancellation = false, onFailure = { it }) {
            throw cancellation
        }
        assertSame(cancellation, result)
    }
}
