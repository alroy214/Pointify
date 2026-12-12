package com.alroy.pointify

import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioImportInputTest {
    @Test
    fun identifiesGifDespitePartialHeaderReads() {
        val bytes = "GIF89a synthetic routing data".encodeToByteArray()
        val stream = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 2))
        }
        val input = stream.readStudioImportInput()
        assertEquals(StudioImportKind.Gif, input.kind)
        assertArrayEquals(bytes, input.bytes)
    }

    @Test
    fun acceptsExactGifByteLimitAndStopsAfterOneExtraByte() {
        val signature = "GIF87a".encodeToByteArray()
        val bytes = ByteArray(STUDIO_GIF_IMPORT_MAX_BYTES + 32).also {
            signature.copyInto(it)
        }
        assertEquals(
            STUDIO_GIF_IMPORT_MAX_BYTES,
            ByteArrayInputStream(bytes, 0, STUDIO_GIF_IMPORT_MAX_BYTES)
                .readStudioImportInput().bytes.size
        )
        val stream = ByteArrayInputStream(bytes)
        val failure = runCatching { stream.readStudioImportInput() }.exceptionOrNull()
        assertTrue(failure is StudioImportLimitFailure)
        assertEquals(StudioImportKind.Gif, (failure as StudioImportLimitFailure).kind)
        assertEquals(31, stream.available())
    }
}
