package com.alroy.pointify

import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NamedCursorTwoInstallationsTest {
    @Test
    fun offlineSaveTravelsToSeparateInstallationWithoutChangingOtherProfile() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.noBackupFilesDir, "two-installed-fixture-${UUID.randomUUID()}")
        val tablet = profile("Tablet")
        val phone = profile("Phone")
        val account = PrivateCursorAccount("two-device-fixture", 100L)
        val bank = FixtureBank(account, listOf(tablet, phone))
        val images = LocalImages(context)
        var firstOnline = true
        val first = client(FixtureGateway(bank), File(directory, "first"), images) { firstOnline }
        val second = client(FixtureGateway(bank), File(directory, "second"), images) { true }
        val cursor = SavedPointer(UUID.randomUUID().toString(), "Offline fixture", StudioState().draft)
        try {
            first.select(tablet.id)
            second.select(phone.id)
            assertNotEquals(first.selected, second.selected)
            firstOnline = false
            checkNotNull(first.captureSave()).invoke(cursor)
            assertEquals(1, first.pending)
            assertEquals(0, bank.writes)

            firstOnline = true
            first.load()
            assertEquals(1, bank.writes)
            assertEquals(0, first.pending)
            second.load()
            assertEquals(phone.id, second.selected)
            assertEquals(emptyList<SavedPointer>(), second.savedIn(phone.id))
            second.select(tablet.id)
            assertEquals(listOf(cursor), second.savedIn(tablet.id))
            assertFalse(second.failed)

            first.load()
            assertEquals(1, bank.writes)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun CoroutineScope.client(
        gateway: FixtureGateway,
        root: File,
        images: LocalImages,
        online: () -> Boolean
    ): NamedCursorSync {
        val binding = checkNotNull(gateway.privateCursorBinding(checkNotNull(gateway.session.value)))
        return NamedCursorSync(
            binding, gateway, gateway, PrivateCursorInstallationProfiles(File(root, "choices")),
            images, this, NamedCursorOutbox(File(root, "outbox")), online
        )
    }

    private fun profile(name: String): NamedCursorProfile {
        val archive = encodeNamedArchive(StudioBackups.capture(StudioState())) { error("No images") }
        return NamedCursorProfile(UUID.randomUUID(), name, archive)
    }

    private fun NamedCursorSync.savedIn(id: UUID): List<SavedPointer> =
        checkNotNull(profiles?.singleOrNull { it.id == id }).archive().metadata.saved

    private class FixtureBank(val account: PrivateCursorAccount, profiles: List<NamedCursorProfile>) {
        var snapshot = CloudBackupSnapshot(
            object : CloudBackupRevision {},
            NamedCursorBank.write(profiles, account)
        )
        var writes = 0
    }

    private class FixtureGateway(private val bank: FixtureBank) :
        CloudBackupGateway, NamedCursorCloudGateway {
        override val session = MutableStateFlow<CloudBackupSession?>(CloudBackupSession())

        override fun privateCursorBinding(session: CloudBackupSession): PrivateCursorRemoteInventory? =
            PrivateCursorRemoteInventory(bank.account, session).takeIf { isCurrent(session) }

        override suspend fun enrollNamedProfiles(session: CloudBackupSession): Boolean =
            error("Fixture already enrolled")

        override suspend fun reviewNamedProfiles(session: CloudBackupSession): CloudBackupSnapshot {
            check(isCurrent(session))
            return bank.snapshot
        }

        override suspend fun saveNamedProfiles(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision?,
            bytes: ByteArray,
            stillSelected: () -> Boolean
        ) {
            check(isCurrent(session) && stillSelected() && expectedRevision === bank.snapshot.revision)
            bank.snapshot = CloudBackupSnapshot(object : CloudBackupRevision {}, bytes.copyOf())
            bank.writes++
        }

        override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot? =
            error("Named sync may not read the legacy backup")

        override suspend fun save(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision?,
            bytes: ByteArray
        ): Unit = error("Named sync may not modify the legacy backup")

        override suspend fun delete(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision
        ): Unit = error("Named sync may not delete the legacy backup")
    }
}
