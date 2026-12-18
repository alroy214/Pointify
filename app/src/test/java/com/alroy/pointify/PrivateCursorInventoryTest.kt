package com.alroy.pointify

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateCursorInventoryTest {
    private val owner = PrivateCursorAccount("owner", 123)
    private val profile = PrivateCursorScope(owner.uid, owner.createdAtMillis, UUID.randomUUID())
    private val inventory = PrivateCursorInventory()

    @Test
    fun lateReadCannotPopulateTheSameOwnerAfterReauthentication() {
        inventory.replaceSession(owner)
        val before = requireNotNull(inventory.beginRead())
        inventory.replaceSession(null)
        assertNull(inventory.beginRead())
        inventory.replaceSession(owner)
        val now = requireNotNull(inventory.beginRead())
        assertFalse(inventory.finishRead(before, setOf(profile)))
        assertTrue(inventory.profiles.isEmpty())
        assertTrue(inventory.finishRead(now, setOf(profile)))
        assertEquals(setOf(profile), inventory.profiles)
    }

    @Test
    fun failedOrForeignRefreshPreservesCurrentSelectionButVerifiedRemovalClearsIt() {
        inventory.replaceSession(owner)
        val read = requireNotNull(inventory.beginRead())
        val newest = requireNotNull(inventory.beginRead())
        assertFalse(inventory.finishRead(read, emptySet()))
        assertTrue(inventory.finishRead(newest, setOf(profile)))
        val selected = requireNotNull(inventory.select(profile.profileId))
        assertFalse(inventory.finishRead(requireNotNull(inventory.beginRead()), null))
        val retired = profile.copy(accountCreatedAtMillis = profile.accountCreatedAtMillis - 1)
        assertFalse(inventory.finishRead(requireNotNull(inventory.beginRead()), setOf(retired)))
        assertSame(selected, inventory.selection)
        assertTrue(inventory.finishRead(requireNotNull(inventory.beginRead()), emptySet()))
        assertNull(inventory.selection)
        assertNull(inventory.select(profile.profileId))
    }

    @Test
    fun reselectingAProfileInvalidatesOperationsCapturedBeforeReselection() {
        inventory.replaceSession(owner)
        assertTrue(inventory.finishRead(requireNotNull(inventory.beginRead()), setOf(profile)))
        val first = requireNotNull(inventory.select(profile.profileId))
        val second = requireNotNull(inventory.select(profile.profileId))
        assertNotSame(first, second)
        assertNull(
            nextPrivateCursorRecord(
                first,
                second,
                profile,
                UUID.randomUUID(),
                null,
                null,
                PrivateCursorChange.SAVE_OR_IMPORT
            )
        )
    }
}
