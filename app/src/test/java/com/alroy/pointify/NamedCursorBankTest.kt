package com.alroy.pointify

import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NamedCursorBankTest {
    private val account = PrivateCursorAccount("fixture-owner", 500L)
    private val studio = StudioState()

    @Test
    fun changingOneCursorDoesNotReplaceAnotherCursorOrProfile() {
        val one = pointer("First")
        val other = pointer("Second")
        val main = profile("Tablet", one, other)
        val remote = profile("Phone", pointer("Phone cursor"))
        val revised = updateNamedCursor(main, one.copy(name = "Updated")) { error("No image") }
        val loaded = NamedCursorBank.read(
            NamedCursorBank.write(listOf(revised, remote), account),
            account
        )
        assertEquals(
            listOf("Second", "Updated"),
            loaded[0].archive().metadata.saved.map {
                it.name
            }
        )
        assertEquals(listOf("Phone cursor"), loaded[1].archive().metadata.saved.map { it.name })
        assertEquals(listOf("First", "Second"), main.archive().metadata.saved.map { it.name })
    }

    @Test
    fun rejectsRecreatedOwnerTruncationDuplicateIdsAndOversize() {
        val profile = profile("Tablet")
        val full = NamedCursorBank.write(listOf(profile), account)
        assertThrows(IllegalArgumentException::class.java) {
            NamedCursorBank.read(full, account.copy(createdAtMillis = 501L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            NamedCursorBank.read(full.copyOf(full.size - 1), account)
        }
        assertThrows(IllegalArgumentException::class.java) {
            NamedCursorBank.write(listOf(profile, profile), account)
        }
        assertThrows(CloudBackupTooLargeException::class.java) {
            NamedCursorBank.write(
                listOf(profile.copy(archive = ByteArray(MAX_CLOUD_BACKUP_BYTES))),
                account
            )
        }
    }

    @Test
    fun initializesFirstNamedProfileFromLegacyWithoutCarryingDeviceAppearance() {
        val pointer = pointer("Previously backed up")
        val legacy = StudioBackups.capture(studio.copy(saved = listOf(pointer), dynamic = true))
        val original = encodeNamedArchive(legacy) { error("No image") }
        val named = profile("Tablet").copy(archive = encodeNamedLegacyMigration(original))
        assertEquals(listOf(pointer), named.archive().metadata.saved)
        assertEquals(studio.dynamic, named.archive().metadata.settings.dynamic)
        assertEquals(legacy, named.copy(archive = original).archive().metadata)
    }

    @Test
    fun replayAcknowledgesSameBytesButDoesNotOverwriteAnIndependentAccountChange() {
        val origin = pointer("Earlier")
        val profile = profile("Tablet", origin)
        val update = origin.copy(name = "Device edit")
        val bytes = packNamedCursor(update) { error("No image") }
        val event =
            PendingNamedCursor(
                UUID.randomUUID(),
                origin.id,
                namedCursorFingerprint(profile, origin.id),
                bytes
            )
        val completed = prepareNamedReplay(profile, event) as NamedCursorReplay.Write
        assertEquals(NamedCursorReplay.AlreadyPresent, prepareNamedReplay(completed.profile, event))
        val other = profile("Tablet", origin.copy(name = "Other device edit"))
        assertEquals(NamedCursorReplay.ChangedRemotely, prepareNamedReplay(other, event))
    }

    private fun pointer(name: String) =
        SavedPointer(UUID.randomUUID().toString(), name, studio.draft)

    private fun profile(name: String, vararg designs: SavedPointer): NamedCursorProfile =
        NamedCursorProfile(
            UUID.randomUUID(),
            name,
            encodeNamedArchive(StudioBackups.capture(studio.copy(saved = designs.toList()))) {
                error("No image")
            }
        )
}
