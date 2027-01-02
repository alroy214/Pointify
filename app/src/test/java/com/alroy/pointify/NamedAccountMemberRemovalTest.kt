package com.alroy.pointify

import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamedAccountMemberRemovalTest {
    @Test
    fun captureBeforeOrDuringRemovalCannotRecreateSelectedMember() {
        val fence = NamedMemberSaveFence()
        val before = fence.capture()
        assertTrue(fence.begin(setOf("selected")))
        val during = fence.capture()
        fence.finish(setOf("selected"))
        assertFalse(fence.admits("selected", before))
        assertFalse(fence.admits("selected", during))
        assertTrue(fence.admits("unrelated", before))
        assertTrue(fence.admits("unrelated", during))
        assertTrue(fence.admits("selected", fence.capture()))
    }

    @Test
    fun fenceNeverEvictsEarlierSelectedMemberAtBound() {
        val fence = NamedMemberSaveFence()
        val ids = (0 until 4096).map(Int::toString).toSet()
        val capture = fence.capture()
        assertTrue(fence.begin(ids))
        fence.finish(ids)
        assertFalse(fence.begin(setOf("overflow")))
        assertFalse(fence.admits("0", capture))
        assertTrue(fence.admits("overflow", capture))
    }

    @Test
    fun authorizedDeletionPreservesOtherProfileAndSharedImage() = runBlocking {
        val f = Fixture()
        val first = checkNotNull(f.editor.remove(f.archive, setOf(f.first.id)))
        val target = first.first().archive()
        assertEquals(listOf(f.second), target.metadata.saved)
        assertEquals(setOf(f.second.id), target.metadata.favorites)
        assertEquals(f.archive.metadata.settings, target.metadata.settings)
        assertArrayEquals(f.imageBytes, target.images.getValue(f.imageId))
        assertArrayEquals(f.other.archive, first.last().archive)
        val empty = checkNotNull(f.editor.remove(target, setOf(f.second.id)))
        assertEquals(f.profileId, empty.first().id)
        assertTrue(empty.first().archive().metadata.saved.isEmpty())
        assertTrue(empty.first().archive().images.isEmpty())
        assertEquals(2, f.attempts)
    }

    @Test
    fun staleSelectedImageAndPendingCannotWrite() = runBlocking {
        val f = Fixture()
        f.pending = setOf(f.first.id)
        assertNull(f.editor.remove(f.archive, setOf(f.first.id)))
        f.pending = emptySet()
        val changed = f.archive.copy(images = mapOf(f.imageId to byteArrayOf(9)))
        assertNull(f.editor.remove(changed, setOf(f.first.id)))
        f.authorized = false
        assertNull(f.editor.remove(f.archive, setOf(f.first.id)))
        assertEquals(0, f.attempts)
    }

    @Test
    fun frozenImageWitnessDoesNotChangeWithOriginalByteArray() = runBlocking {
        val f = Fixture()
        val frozen = f.archive.removalWitness()
        f.imageBytes[0] = 9
        assertArrayEquals(byteArrayOf(1, 2, 3), frozen.images.getValue(f.imageId))
        assertNull(f.editor.remove(f.archive, setOf(f.first.id)))
        assertEquals(0, f.attempts)
        assertTrue(f.editor.remove(frozen, setOf(f.first.id)) != null)
        assertEquals(1, f.attempts)
    }

    @Test
    fun revisionConflictDoesNotRetry() = runBlocking {
        val f = Fixture()
        f.beforeWrite = { f.revision = object : CloudBackupRevision {} }
        assertTrue(runCatching { f.editor.remove(f.archive, setOf(f.first.id)) }.isFailure)
        assertEquals(0, f.attempts)
    }

    @Test
    fun missingAcknowledgementIsNeverRetried() = runBlocking {
        val f = Fixture()
        f.loseAcknowledgement = true
        val result = runCatching { f.editor.remove(f.archive, setOf(f.first.id)) }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(1, f.attempts)
        assertEquals(listOf(f.second), f.bank.first().archive().metadata.saved)
    }

    @Test
    fun changedAccountBeforeCasAndWrongReadbackAreNotSuccess() = runBlocking {
        val f = Fixture()
        f.beforeWrite = { f.authorized = false }
        assertTrue(runCatching { f.editor.remove(f.archive, setOf(f.first.id)) }.isFailure)
        assertEquals(0, f.attempts)
        f.authorized = true
        f.beforeWrite = {}
        f.afterWrite = { f.bank = f.original }
        assertNull(f.editor.remove(f.archive, setOf(f.first.id)))
        assertEquals(1, f.attempts)
    }

    private class Fixture {
        val profileId = UUID.randomUUID()
        val imageId = UUID.randomUUID().toString()
        val imageBytes = byteArrayOf(1, 2, 3)
        val first = SavedPointer(
            UUID.randomUUID().toString(),
            "First",
            StudioState().draft.copy(imageId = imageId).validated()
        )
        val second = SavedPointer(UUID.randomUUID().toString(), "Second", first.design)
        val archive = StudioBackupArchive(
            StudioBackups.capture(StudioState(saved = listOf(first, second), favorites = setOf(first.id, second.id))),
            mapOf(imageId to imageBytes)
        )
        val other = NamedCursorProfile(UUID.randomUUID(), "Other", checkNotNull(archive.exactBytes()))
        val original = listOf(NamedCursorProfile(profileId, "Target", checkNotNull(archive.exactBytes())), other)
        var bank = original
        var revision: CloudBackupRevision = object : CloudBackupRevision {}
        var attempts = 0
        var authorized = true
        var pending = emptySet<String>()
        var loseAcknowledgement = false
        var beforeWrite: () -> Unit = {}
        var afterWrite: () -> Unit = {}
        val editor = NamedAccountMemberRemoval(
            profileId,
            { revision to bank },
            { expected, replacement, current ->
                beforeWrite()
                check(current() && revision === expected)
                attempts++
                bank = replacement
                revision = object : CloudBackupRevision {}
                afterWrite()
                if (loseAcknowledgement) throw IOException("Synthetic lost acknowledgement")
            },
            { authorized },
            { ids -> ids.any { it in pending } }
        )
    }
}
