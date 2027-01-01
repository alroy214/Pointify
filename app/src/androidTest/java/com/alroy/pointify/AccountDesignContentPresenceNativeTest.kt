package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.AccountContentPresence
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioBackupArchive
import com.alroy.pointify.core.StudioBackupOperations
import com.alroy.pointify.core.StudioBackups
import com.alroy.pointify.core.StudioState
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.CRC32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountDesignContentPresenceNativeTest {
    @Test
    fun realDecodedContentDeterminesStatusWithoutGrantingProvenance() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val images = LocalImages(context)
        val operations = StudioBackupOperations(context)
        val archiveId = UUID.randomUUID().toString()
        val pointer = SavedPointer(
            UUID.randomUUID().toString(),
            "Synthetic account design",
            PointerDesign(imageId = archiveId)
        )
        // Both encodings have exactly the same pixels; the archive carries an extra PNG chunk.
        val source = pngWithTextChunk(png(Color.BLUE))
        val archive = StudioBackupArchive(
            StudioBackups.capture(StudioState(saved = listOf(pointer))),
            mapOf(archiveId to source)
        )
        val row = AccountCopyRow(pointer, "synthetic-account-key")
        val localId = images.importBytes(png(Color.BLUE))
        try {
            assertFalse(source.contentEquals(images.exportBytes(localId)))
            val local = pointer.copy(
                id = UUID.randomUUID().toString(),
                design = pointer.design.copy(imageId = localId)
            )
            val unlinked = StudioState(saved = listOf(local))
            val equivalent = accountCopyPresence(
                listOf(row),
                unlinked,
                operations.accountContentComparator(archive)
            )
            assertEquals(setOf(row.key), equivalent.exact)
            assertEquals(emptySet<String>(), equivalent.local)
            assertEquals(emptySet<String>(), equivalent.missing)
            val missing = accountCopyPresence(
                listOf(row),
                StudioState(),
                operations.accountContentComparator(archive)
            )
            assertEquals(setOf(row.key), missing.missing)
            assertLinkedChanges(operations, images, archive, row, local)
        } finally {
            images.remove(localId)
        }
    }

    private fun assertLinkedChanges(
        operations: StudioBackupOperations,
        images: LocalImages,
        archive: StudioBackupArchive,
        row: AccountCopyRow,
        local: SavedPointer
    ) {
        val changedId = images.importBytes(png(Color.RED))
        try {
            val linked = StudioState(
                saved = listOf(local),
                accountDesignCopies = mapOf(row.key to (local.id + "|" + local.design.imageId))
            )
            assertEquals(
                true,
                operations.accountContentComparator(archive)
                    .linkedCopyAlreadyPresent(linked, row.key, row.pointer)
            )
            val changed = linked.copy(
                saved = listOf(local.copy(design = local.design.copy(imageId = changedId)))
            )
            val comparison = operations.accountContentComparator(archive)
            assertEquals(
                AccountContentPresence.Changed,
                comparison.presence(changed, row.key, row.pointer)
            )
            assertFalse(comparison.linkedCopyAlreadyPresent(changed, row.key, row.pointer))
            images.remove(changedId)
            val unreadable = operations.accountContentComparator(archive)
            assertEquals(
                AccountContentPresence.Unknown,
                unreadable.presence(changed, row.key, row.pointer)
            )
            assertFalse(unreadable.linkedCopyAlreadyPresent(changed, row.key, row.pointer))
        } finally {
            images.remove(changedId)
        }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** Add legal ancillary metadata directly before IEND, with its own PNG CRC. */
    private fun pngWithTextChunk(png: ByteArray): ByteArray {
        val end = png.size - 12
        check(png.copyOfRange(end + 4, end + 8).contentEquals("IEND".toByteArray()))
        val typeAndData = "tEXtSource".toByteArray() + byteArrayOf(0) + "fixture".toByteArray()
        val crc = CRC32().apply { update(typeAndData) }
        return png.copyOfRange(0, end) +
            ByteBuffer.allocate(4).putInt(typeAndData.size - 4).array() +
            typeAndData + ByteBuffer.allocate(4).putInt(crc.value.toInt()).array() +
            png.copyOfRange(end, png.size)
    }
}
