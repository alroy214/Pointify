package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateCursorInstallationProfilesTest {
    @Test
    fun recreatingStoreKeepsDefaultAndSeparatesAccountsIncarnationsAndInstallations() {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
        val one = File(root, "cursor-fixture-${UUID.randomUUID()}")
        val two = File(root, "cursor-fixture-${UUID.randomUUID()}")
        try {
            val owner = PrivateCursorAccount("synthetic-one", 1L)
            val original = PrivateCursorInstallationProfiles(one).defaultProfile(owner)
            assertEquals(original, PrivateCursorInstallationProfiles(one).defaultProfile(owner))
            assertNotEquals(
                original.profileId,
                PrivateCursorInstallationProfiles(
                    one
                ).defaultProfile(owner.copy(createdAtMillis = 2L)).profileId
            )
            assertNotEquals(
                original.profileId,
                PrivateCursorInstallationProfiles(
                    one
                ).defaultProfile(owner.copy(uid = "synthetic-two")).profileId
            )
            assertNotEquals(
                original.profileId,
                PrivateCursorInstallationProfiles(two).defaultProfile(owner).profileId
            )
        } finally {
            one.listFiles()?.forEach { it.delete() }
            two.listFiles()?.forEach { it.delete() }
            one.delete()
            two.delete()
        }
    }

    @Test
    fun remembersOnlyAnExactVerifiedProfileAndDoesNotOverwriteOnStaleLists() {
        val root = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
        val directory = File(root, "cursor-selection-fixture-${UUID.randomUUID()}")
        try {
            val owner = PrivateCursorAccount("synthetic-owner", 11L)
            val store = PrivateCursorInstallationProfiles(directory)
            val original = store.defaultProfile(owner)
            val other = original.copy(profileId = UUID.randomUUID())
            val foreign = other.copy(accountUid = "synthetic-foreign")
            val reincarnated = owner.copy(createdAtMillis = 12L)
            assertNull(store.restoreSelection(owner, setOf(original, other)))
            assertTrue(store.rememberSelection(owner, other, setOf(original, other)))
            val reopened = PrivateCursorInstallationProfiles(directory)
            assertNull(reopened.restoreSelection(owner, emptySet()))
            assertNull(reopened.restoreSelection(owner, setOf(original, foreign)))
            assertNull(reopened.restoreSelection(reincarnated, setOf(other)))
            assertFalse(reopened.rememberSelection(owner, foreign, setOf(foreign)))
            assertFalse(reopened.rememberSelection(owner, original, emptySet()))
            assertEquals(other, reopened.restoreSelection(owner, setOf(original, other)))
            assertEquals(original, reopened.defaultProfile(owner))
        } finally {
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
        }
    }
}
