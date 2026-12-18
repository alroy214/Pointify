package com.alroy.pointify.community.firebase

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SparkPrivateBackupLeavesTest {
    private val fence = SparkPrivateBackupErasure.Fence("test-owner", 2L, "a".repeat(64))
    private val calls = mutableListOf<String>()

    @Test
    fun erasesNamedFirstAndIndependentlyChecksBothLeaves() = runBlocking {
        val named = Leaf("named")
        val legacy = Leaf("current")
        assertEquals(
            SparkPrivateBackupErasure.Phase.PrivateBackupAbsent,
            erasePrivateBackupLeaves(fence, legacy, named)
        )
        assertEquals(listOf("named", "current"), calls)
        assertTrue(verifyPrivateBackupLeavesAbsent(fence, legacy, named))
        named.reappear()
        assertFalse(verifyPrivateBackupLeavesAbsent(fence, legacy, named))
    }

    @Test
    fun lostNamedDeleteAcknowledgementNeverClaimsSuccessAndCanResume() = runBlocking {
        val named = Leaf("named", failAfterDelete = true)
        val legacy = Leaf("current")
        assertEquals(
            SparkPrivateBackupErasure.Phase.ReconcileRequired,
            erasePrivateBackupLeaves(fence, legacy, named)
        )
        assertEquals(listOf("named"), calls)
        assertEquals(
            SparkPrivateBackupErasure.Phase.PrivateBackupAbsent,
            erasePrivateBackupLeaves(fence, legacy, named)
        )
        assertEquals(listOf("named", "current"), calls)
    }

    private inner class Leaf(
        private val label: String,
        private val failAfterDelete: Boolean = false
    ) : SparkPrivateBackupErasure.Port {
        private var version: Instant? = Instant.EPOCH

        fun reappear() {
            version = Instant.ofEpochSecond(1)
        }

        override suspend fun readFence() = fence
        override suspend fun readBackupVersion() = version
        override suspend fun removeBackup(version: Instant) {
            check(version == this.version)
            calls += label
            this.version = null
            check(!failAfterDelete) { "Simulated lost delete acknowledgement" }
        }
    }
}
