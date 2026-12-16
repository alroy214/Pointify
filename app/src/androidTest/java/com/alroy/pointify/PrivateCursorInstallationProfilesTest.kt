package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
            assertNotEquals(original.profileId,
                PrivateCursorInstallationProfiles(one).defaultProfile(owner.copy(createdAtMillis = 2L)).profileId)
            assertNotEquals(original.profileId,
                PrivateCursorInstallationProfiles(one).defaultProfile(owner.copy(uid = "synthetic-two")).profileId)
            assertNotEquals(original.profileId, PrivateCursorInstallationProfiles(two).defaultProfile(owner).profileId)
        } finally {
            one.listFiles()?.forEach { it.delete() }
            two.listFiles()?.forEach { it.delete() }
            one.delete()
            two.delete()
        }
    }
}
