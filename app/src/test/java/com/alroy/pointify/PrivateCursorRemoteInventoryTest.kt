package com.alroy.pointify

import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateCursorRemoteInventoryTest {
    private val account = PrivateCursorAccount("test-owner", 5000L)
    private val id = UUID(1L, 2L)
    private val scope = PrivateCursorScope(account.uid, account.createdAtMillis, id)

    @Test
    fun rejectsLegacyForeignTruncatedAndDuplicateIndexes() {
        assertNull(decodePrivateCursorIndex("legacy snapshot".toByteArray(), account))
        assertNull(decodePrivateCursorIndex(index(3000L, id), account))
        assertNull(decodePrivateCursorIndex(index(5000L, id).copyOf(20), account))
        assertNull(decodePrivateCursorIndex(index(5000L, id, id), account))
    }

    @Test
    fun loadsVerifiedRemoteIndexAndKeepsSelectionOnLegacy() = runBlocking {
        val inventory = PrivateCursorInventory().apply { replaceSession(account) }
        val gateway = ReadGateway()
        val binding = PrivateCursorRemoteInventory(account, gateway.origin)
        gateway.result = { snapshot(index(account.createdAtMillis, id)) }
        assertTrue(refreshPrivateCursorInventory(gateway, inventory, binding))
        assertEquals(setOf(scope), inventory.profiles)
        assertEquals(scope, inventory.select(id)?.scope)
        gateway.result = { snapshot("legacy snapshot".toByteArray()) }
        assertFalse(refreshPrivateCursorInventory(gateway, inventory, binding))
        assertEquals(scope, inventory.selection?.scope)
    }

    @Test
    fun rejectsResultWhenAccountChangesDuringServerRead() = runBlocking {
        val inventory = PrivateCursorInventory().apply { replaceSession(account) }
        val gateway = ReadGateway()
        gateway.result = {
            gateway.session.value = CloudBackupSession()
            snapshot(index(account.createdAtMillis, id))
        }
        val binding = PrivateCursorRemoteInventory(account, gateway.origin)
        assertFalse(refreshPrivateCursorInventory(gateway, inventory, binding))
        assertTrue(inventory.profiles.isEmpty())
    }

    private fun snapshot(bytes: ByteArray) =
        CloudBackupSnapshot(object : CloudBackupRevision {}, bytes)

    private fun index(creation: Long, vararg ids: UUID): ByteArray =
        ByteBuffer.allocate(16 + ids.size * 16).apply {
            putInt(0x50464931)
            putLong(creation)
            putInt(ids.size)
            ids.forEach {
                putLong(it.mostSignificantBits)
                putLong(it.leastSignificantBits)
            }
        }.array()

    private class ReadGateway : CloudBackupGateway {
        val origin = CloudBackupSession()
        override val session = MutableStateFlow<CloudBackupSession?>(origin)
        var result: () -> CloudBackupSnapshot? = { null }

        override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? {
            check(session === origin)
            return result()
        }

        override suspend fun save(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision?,
            bytes: ByteArray
        ): Unit = error("Inventory must never write")

        override suspend fun delete(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision
        ): Unit = error("Inventory must never delete")
    }
}
