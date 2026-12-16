package com.alroy.pointify.community

import org.junit.Assert.*
import org.junit.Test

class CommunityTransferTest {
    private val pointer = CommunityPointer("Arrow", -1, -16777216, 28.0, 1.5, 1.0, 0.16, 0.12)
    @Test fun rejectsOutOfRangeAndNonfinitePointers() {
        assertThrows(IllegalArgumentException::class.java) { pointer.copy(size = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { pointer.copy(fill = 0) }
        assertThrows(IllegalArgumentException::class.java) { pointer.copy(shape = "Unknown") }
    }
    @Test fun boundsAndCopiesImageBytes() {
        val bytes = byteArrayOf(1)
        val payload = CommunityDesignPayload(pointer, bytes)
        bytes[0] = 5
        val copy = requireNotNull(payload.imageCopy())
        assertEquals(1, copy[0].toInt())
        copy[0] = 9
        assertEquals(1, requireNotNull(payload.imageCopy())[0].toInt())
        assertThrows(IllegalArgumentException::class.java) { CommunityDesignPayload(pointer, ByteArray(51201)) }
        assertThrows(IllegalArgumentException::class.java) { CommunityDesignPayload(pointer, ByteArray(0)) }
    }
    @Test fun mergeDeduplicatesAndRefreshesMetadata() {
        val d = GalleryDesign("a","u","User","Arrow","",CommunityCategory.CLASSIC,1)
        assertEquals(listOf(d.copy(rating = 2)), mergeCatalog(listOf(d), listOf(d.copy(rating = 2))))
    }
}
