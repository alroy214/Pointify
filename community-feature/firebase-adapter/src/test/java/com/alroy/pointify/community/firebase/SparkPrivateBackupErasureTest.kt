package com.alroy.pointify.community.firebase

import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SparkPrivateBackupErasureTest {
    private val expected = SparkPrivateBackupErasure.Fence("fixture_owner", 1L, "a".repeat(64))
    private val version = Instant.parse("2026-12-14T15:00:00Z")

    @Test
    fun versionBoundCleanupCanResumeAfterAnUnknownReceipt() = runBlocking {
        val port = Fixture()
        port.failReceipt = true
        val stage = SparkPrivateBackupErasure(port)
        assertEquals(SparkPrivateBackupErasure.Phase.ReconcileRequired, stage.run(expected))
        assertEquals(1, port.removals)
        assertEquals(SparkPrivateBackupErasure.Phase.PrivateBackupAbsent, stage.run(expected))
        assertEquals(1, port.removals)
    }

    @Test
    fun anotherUidOrIncarnationCannotStartCleanup() = runBlocking {
        val port = Fixture()
        val stage = SparkPrivateBackupErasure(port)
        port.fence = expected.copy(uid = "fixture_peer")
        assertEquals(SparkPrivateBackupErasure.Phase.ReconcileRequired, stage.run(expected))
        port.fence = expected.copy(accountCreatedAtMillis = 2L)
        assertEquals(SparkPrivateBackupErasure.Phase.ReconcileRequired, stage.run(expected))
        assertEquals(0, port.removals)
    }

    @Test
    fun aRecreatedBackupIsNotReportedAsAbsent() = runBlocking {
        val port = Fixture()
        port.recreate = true
        val stage = SparkPrivateBackupErasure(port)
        assertEquals(SparkPrivateBackupErasure.Phase.ReconcileRequired, stage.run(expected))
        assertEquals(1, port.removals)
    }

    private inner class Fixture : SparkPrivateBackupErasure.Port {
        var fence = expected
        var present: Instant? = version
        var removals = 0
        var failReceipt = false
        var recreate = false
        override suspend fun readFence() = fence
        override suspend fun readBackupVersion() = present

        override suspend fun removeBackup(version: Instant) {
            check(version == present)
            removals++
            present = if (recreate) version.plusSeconds(1L) else null
            if (failReceipt) throw IllegalStateException("fixture lost receipt")
        }
    }
}
