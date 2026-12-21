package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularFirstPublicationWritesTest {
    @Test
    fun sameTimestampAndOperationBindExactlyTheThreeWriteShapes() {
        val time = Any()
        val nonce = "9".repeat(64)
        val writes = regularFirstPublicationWrites("synthetic_1", nonce, time)

        assertEquals(setOf("status", "updatedAt", "publishedAt"), writes.marker.keys)
        assertEquals("published", writes.marker["status"])
        assertSame(time, writes.marker["updatedAt"])
        assertSame(time, writes.marker["publishedAt"])
        assertEquals(setOf("schema", "operationId", "committedAt"), writes.head.keys)
        assertEquals(nonce, writes.head["operationId"])
        assertSame(time, writes.head["committedAt"])
        assertEquals(
            writes.head + mapOf("designId" to "synthetic_1", "action" to "publish"),
            writes.receipt
        )
    }

    @Test
    fun generatedOperationIdsAreOpaqueAndDistinct() {
        val a = newRegularPublicationOperationId()
        val b = newRegularPublicationOperationId()
        assertTrue(a.matches(Regex("[0-9a-f]{64}")))
        assertTrue(b.matches(Regex("[0-9a-f]{64}")))
        assertNotEquals(a, b)
    }

    @Test(expected = IllegalArgumentException::class)
    fun arbitraryDocumentPathIsNotAValidOperationId() {
        regularFirstPublicationWrites("synthetic_1", "invalid/path", Any())
    }
    @Test
    fun onlyCurrentUnpublishedRegularSlotCanCreateReceipt() {
        fun eligible(id: String = "owner_1", owner: String = "owner", slot: String = "1",
                     status: String = "draft", image: Boolean = false, previous: Boolean = false) =
            isFirstRegularPublicationDraft(id, "owner", owner, slot, 1L, image, status, previous)
        assertTrue(eligible())
        assertTrue(!eligible(owner = "another"))
        assertTrue(!eligible(id = "owner_2"))
        assertTrue(!eligible(id = "owner_01", slot = "01"))
        assertTrue(!eligible(id = "owner_11", slot = "11"))
        assertTrue(!eligible(status = "published"))
        assertTrue(!eligible(status = "hidden"))
        assertTrue(!eligible(previous = true))
        assertTrue(!eligible(image = true))
    }
}
