package com.alroy.pointify.designer

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertSpriteTransferTest {
    @Test
    fun secondSheetReusesJournaledDownloadAndMovesOnlyCompletedBytes() = runBlocking {
        val system = FakeExpertDownloads()
        val first = ExpertSpriteTransfer(system) { error("Not complete") }
        assertEquals(ExpertTransferState.ACTIVE, first.start().state)
        val second =
            ExpertSpriteTransfer(system) { assertEquals("pack", it.bufferedReader().readText()) }
        assertEquals(ExpertTransferState.ACTIVE, second.start().state)
        assertEquals(1, system.started)
        system.next = ExpertSystemStatus(ExpertSystemState.PAUSED, 42L, ExpertSpritePack.BYTES)
        assertEquals(ExpertTransferStatus(ExpertTransferState.PAUSED, 42), second.refresh())
        assertTrue(system.removed.isEmpty())
        system.next =
            ExpertSystemStatus(
                ExpertSystemState.COMPLETE,
                ExpertSpritePack.BYTES,
                ExpertSpritePack.BYTES
            )
        assertEquals(ExpertTransferState.READY, second.refresh().state)
        assertEquals(listOf(77L), system.removed)
        assertNull(system.id)
    }

    @Test
    fun removesCancelledFailedAndOversizedDownloads() = runBlocking {
        val system = FakeExpertDownloads()
        val transfer = ExpertSpriteTransfer(system) { error("Must not install") }
        transfer.start()
        assertEquals(ExpertTransferState.IDLE, transfer.cancel().state)
        transfer.start()
        system.next = ExpertSystemStatus(ExpertSystemState.COMPLETE, ExpertSpritePack.BYTES + 1, -1)
        assertEquals(ExpertTransferState.FAILED, transfer.refresh().state)
        transfer.start()
        system.next = ExpertSystemStatus(ExpertSystemState.NO_SPACE, 42L, -1)
        assertEquals(ExpertTransferState.NO_SPACE, transfer.refresh().state)
        assertEquals(listOf(77L, 77L, 77L), system.removed)
    }

    @Test
    fun cancellationWhileVerifyingPreservesCompletedTransferForReopen() {
        val system = completedTransfer()
        val cancelled = ExpertSpriteTransfer(system) { throw CancellationException("sheet closed") }
        assertThrows(CancellationException::class.java) {
            runBlocking { cancelled.refresh() }
        }
        assertEquals(77L, system.id)
        assertTrue(system.removed.isEmpty())
        val reopened = ExpertSpriteTransfer(system) {}
        assertEquals(ExpertTransferState.READY, runBlocking { reopened.refresh() }.state)
    }

    @Test
    fun rejectedInstallDoesNotLeaveReadyOrKeepUntrustedDownloadedFile() = runBlocking {
        val system = completedTransfer()
        val transfer = ExpertSpriteTransfer(system) { throw IOException("bad digest") }
        assertEquals(ExpertTransferState.FAILED, transfer.refresh().state)
        assertEquals(listOf(77L), system.removed)
        assertNull(system.id)
    }

    private fun completedTransfer() = FakeExpertDownloads().apply {
        id = 77L
        next =
            ExpertSystemStatus(
                ExpertSystemState.COMPLETE,
                ExpertSpritePack.BYTES,
                ExpertSpritePack.BYTES
            )
    }

    private class FakeExpertDownloads : ExpertSpriteDownloads {
        var id: Long? = null
        var started = 0
        var next: ExpertSystemStatus? = null
        val removed = mutableListOf<Long>()
        override fun savedId() = id
        override fun enqueue(): Long {
            started++
            return 77L
        }
        override fun record(id: Long) {
            this.id = id
        }
        override fun query(id: Long) = next
        override fun open(id: Long) = "pack".byteInputStream()
        override fun remove(id: Long) {
            removed.add(id)
        }
        override fun clear() {
            id = null
        }
    }
}
