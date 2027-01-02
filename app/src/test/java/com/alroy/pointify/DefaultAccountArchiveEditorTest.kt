package com.alroy.pointify

import com.alroy.pointify.core.AccountContentComparator
import com.alroy.pointify.core.AccountCopyBackup
import com.alroy.pointify.core.RetainedExpertRecipe
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupFiles
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultAccountArchiveEditorTest {
    @Test
    fun removeOnlyReviewedMemberPreservesSharedImagesFavoritesAndSettings() = runBlocking {
        val fixture = Fixture()
        val result = checkNotNull(fixture.editor.remove(fixture.archive, setOf(fixture.first.id)))
        assertEquals(listOf(fixture.second), result.metadata.saved)
        assertEquals(setOf(fixture.second.id), result.metadata.favorites)
        assertEquals(fixture.archive.metadata.settings, result.metadata.settings)
        assertArrayEquals(fixture.imageBytes, result.images.getValue(fixture.imageId))
        assertEquals(1, fixture.gateway.writes)
        val empty = checkNotNull(fixture.editor.remove(result, setOf(fixture.second.id)))
        assertTrue(empty.metadata.saved.isEmpty())
        assertTrue(empty.images.isEmpty())
        assertEquals(fixture.archive.metadata.settings, empty.metadata.settings)
        assertEquals(2, fixture.gateway.writes)
    }

    @Test
    fun selectedMemberDriftAndAccountChangeNeverWrite() = runBlocking {
        val fixture = Fixture()
        val changedImage = mapOf(fixture.imageId to byteArrayOf(9))
        fixture.gateway.replace(fixture.archive.copy(images = changedImage))
        assertNull(fixture.editor.remove(fixture.archive, setOf(fixture.first.id)))
        assertEquals(0, fixture.gateway.writes)
        fixture.gateway.replace(fixture.archive)
        fixture.gateway.session.value = CloudBackupSession()
        assertNull(fixture.editor.remove(fixture.archive, setOf(fixture.first.id)))
        assertEquals(0, fixture.gateway.writes)
    }

    @Test
    fun editedLocalBackupPreservesActualBytesAndUnrelatedSharedImage() = runBlocking {
        val fixture = Fixture()
        val localId = UUID.randomUUID().toString()
        val current = fixture.first.copy(design = fixture.first.design.copy(imageId = localId))
        val existing = AccountCopyBackup(
            fixture.first,
            fixture.archive.images,
            current,
            mapOf(localId to fixture.imageBytes)
        )
        assertNotNull(fixture.editor.backup(fixture.archive, existing))
        assertEquals(0, fixture.gateway.writes)
        val changed = existing.copy(
            current = current.copy(name = "Updated cursor"),
            currentImages = mapOf(localId to byteArrayOf(7, 8))
        )
        val result = checkNotNull(fixture.editor.backup(fixture.archive, changed))
        val updated = result.metadata.saved.single { it.id == fixture.first.id }
        assertEquals(changed.current, updated)
        assertArrayEquals(byteArrayOf(7, 8), result.images.getValue(localId))
        assertArrayEquals(fixture.imageBytes, result.images.getValue(fixture.imageId))
        assertEquals(fixture.second, result.metadata.saved.single { it.id == fixture.second.id })
        assertEquals(fixture.archive.metadata.settings, result.metadata.settings)
        assertEquals(1, fixture.gateway.writes)
    }

    @Test
    fun unknownOrUnencodableBackupDoesNotWrite() = runBlocking {
        val fixture = Fixture()
        val missingImage = AccountCopyBackup(fixture.first, fixture.archive.images, fixture.first)
        assertNull(fixture.editor.backup(fixture.archive, missingImage))
        val changed = fixture.first.copy(
            design = fixture.first.design.copy(microPointer = true).validated()
        )
        assertTrue(changed.design.microPointer)
        val unencodable = missingImage.copy(
            current = changed,
            currentImages = fixture.archive.images
        )
        assertNull(fixture.editor.backup(fixture.archive, unencodable))
        assertEquals(0, fixture.gateway.writes)
    }

    @Test
    fun revisionConflictAndUnconfirmedReadbackAreNotSuccess() = runBlocking {
        val fixture = Fixture()
        fixture.gateway.beforeSave = { fixture.gateway.replace(fixture.archive) }
        val conflict = runCatching {
            fixture.editor.remove(fixture.archive, setOf(fixture.first.id))
        }
        assertTrue(conflict.isFailure)
        assertEquals(0, fixture.gateway.writes)
        fixture.gateway.beforeSave = {}
        fixture.gateway.afterSave = { fixture.gateway.replace(fixture.archive) }
        assertNull(fixture.editor.remove(fixture.archive, setOf(fixture.first.id)))
        assertEquals(1, fixture.gateway.writes)
    }

    @Test
    fun linkedUnlinkedAndUnloadedPresenceNeverConfuseSelectionWithAccountMembership() {
        val fixture = Fixture()
        val first = AccountCopyRow(fixture.first, "first")
        val second = AccountCopyRow(fixture.second, "second")
        val rows = listOf(first, second)
        val linked = fixture.first.copy(id = UUID.randomUUID().toString())
        val unknown = fixture.second.copy(id = UUID.randomUUID().toString())
        val state = StudioState().copy(
            saved = listOf(linked, unknown),
            accountDesignCopies = mapOf(first.key to (linked.id + "|" + fixture.imageId))
        )
        assertEquals(setOf(first.key, second.key), accountCopyPresence(rows, null).unresolved)
        val comparator =
            AccountContentComparator(fixture.archive.images, { fixture.imageBytes }, { it })
        val presence = accountCopyPresence(rows, state, comparator)
        assertEquals(setOf(first.key), presence.local)
        assertEquals(setOf(first.key, second.key), presence.exact)
        assertTrue(presence.unresolved.isEmpty())
        // Multiple byte-proven equivalent local designs still give no removal provenance.
        assertEquals(setOf(first.key), presence.local)
        assertEquals(
            setOf(first.key, second.key),
            accountCopyPresence(rows, StudioState(), comparator).missing
        )
    }

    @Test
    fun retainedRecipeSurvivesLegacyArchiveUpgradeAndSharedImageCollision() = runBlocking {
        val fixture = Fixture()
        val bytes = byteArrayOf(7, 8, 9)
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        val recipe = RetainedExpertRecipe(fixture.imageId, hash, 19L, listOf(3L) + List(11) { 0L })
        val edited = fixture.first.copy(design = fixture.first.design.copy(expertRecipe = recipe))
        val result = checkNotNull(
            fixture.editor.backup(
                fixture.archive,
                AccountCopyBackup(
                    fixture.first,
                    fixture.archive.images,
                    edited,
                    mapOf(fixture.imageId to bytes)
                )
            )
        )
        val updated = result.metadata.saved.single { it.id == fixture.first.id }
        val target = checkNotNull(updated.design.imageId)
        assertTrue(target != fixture.imageId)
        assertEquals(recipe.copy(imageId = target), updated.design.expertRecipe)
        assertEquals(StudioBackups.VERSION, result.metadata.version)
        assertArrayEquals(bytes, result.images.getValue(target))
        assertArrayEquals(fixture.imageBytes, result.images.getValue(fixture.imageId))
        assertEquals(fixture.second, result.metadata.saved.single { it.id == fixture.second.id })
        assertEquals(fixture.archive.metadata.settings, result.metadata.settings)
        assertEquals(1, fixture.gateway.writes)
    }

    @Test
    fun reboundRecipeWithoutLinkRequiresActualBytesAndDoesNotGrantDeviceRemoval() {
        val fixture = Fixture()
        val hash = MessageDigest.getInstance("SHA-256").digest(fixture.imageBytes)
            .joinToString("") { "%02x".format(it) }
        val record = RetainedExpertRecipe(fixture.imageId, hash, 19L, listOf(3L) + List(11) { 0L })
        val source = fixture.first.copy(design = fixture.first.design.copy(expertRecipe = record))
        val row = AccountCopyRow(source, "expert")
        val localId = UUID.randomUUID().toString()
        val local = source.copy(
            id = UUID.randomUUID().toString(),
            name = "Renamed local design",
            design = source.design.copy(
                imageId = localId,
                expertRecipe = record.copy(imageId = localId)
            )
        )
        val state = StudioState(saved = listOf(local))
        val unknown = accountCopyPresence(listOf(row), state)
        assertEquals(setOf(row.key), unknown.unresolved)
        assertTrue(unknown.local.isEmpty() && unknown.exact.isEmpty())
        val comparator =
            AccountContentComparator(fixture.archive.images, { fixture.imageBytes }, { it })
        val presence = accountCopyPresence(listOf(row), state, comparator)
        assertEquals(setOf(row.key), presence.exact)
        assertTrue(presence.local.isEmpty() && presence.unresolved.isEmpty())
        val actions = AccountCopyActions(
            selected = setOf(row.key),
            local = presence.local,
            exact = presence.exact,
            enabled = true,
            select = {},
            download = {},
            remove = {},
            canRemoveDevice = true,
            canRemoveAccount = false
        )
        assertTrue(!actions.canRemove(row))
        assertTrue(presence.missing.isEmpty())
    }

    private class Fixture {
        val imageId = UUID.randomUUID().toString()
        val imageBytes = byteArrayOf(1, 2, 3)
        private val state = StudioState()
        private val design = state.draft.copy(imageId = imageId).validated()
        val first = SavedPointer(UUID.randomUUID().toString(), "First cursor", design)
        val second = SavedPointer(UUID.randomUUID().toString(), "Second cursor", design)
        val archive = StudioBackupArchive(
            StudioBackups.capture(
                state.copy(saved = listOf(first, second), favorites = setOf(first.id, second.id))
            ),
            mapOf(imageId to imageBytes)
        )
        val gateway = FakeGateway(archive)
        val editor = DefaultAccountArchiveEditor(gateway, gateway.origin) {
            gateway.isCurrent(gateway.origin)
        }
    }

    private class FakeGateway(initial: StudioBackupArchive) : CloudBackupGateway {
        val origin = CloudBackupSession()
        override val session = MutableStateFlow<CloudBackupSession?>(origin)
        private var snapshot = snapshot(initial)
        var beforeSave: () -> Unit = {}
        var afterSave: () -> Unit = {}
        var writes = 0
            private set

        fun replace(archive: StudioBackupArchive) {
            snapshot = snapshot(archive)
        }

        override suspend fun review(session: CloudBackupSession): CloudBackupSnapshot {
            check(isCurrent(session))
            return snapshot
        }

        override suspend fun save(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision?,
            bytes: ByteArray
        ) {
            beforeSave()
            check(isCurrent(session) && expectedRevision === snapshot.revision)
            snapshot = CloudBackupSnapshot(object : CloudBackupRevision {}, bytes)
            writes++
            afterSave()
        }

        override suspend fun delete(
            session: CloudBackupSession,
            expectedRevision: CloudBackupRevision
        ) = error("Whole archive deletion is forbidden")

        private fun snapshot(archive: StudioBackupArchive): CloudBackupSnapshot {
            val bytes = ByteArrayOutputStream().also { output ->
                StudioBackupFiles.write(output, archive.metadata, archive.images::getValue)
            }.toByteArray()
            return CloudBackupSnapshot(object : CloudBackupRevision {}, bytes)
        }
    }
}
