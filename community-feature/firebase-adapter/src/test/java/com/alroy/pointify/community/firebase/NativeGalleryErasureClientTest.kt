package com.alroy.pointify.community.firebase

import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeGalleryErasureClientTest {
    @Test
    fun exactContractDistinguishesLegacyAndGallery() {
        val old = mapOf("schema" to 1L, "ownerIndexVersion" to 1L, "writerFenceVersion" to 1L, "publicReaderVersion" to 1L)
        val current = mapOf("schema" to 2L, "ownerIndexVersion" to 1L, "writerFenceVersion" to 2L,
            "publicReaderVersion" to 2L, "galleryRetirementVersion" to 1L)
        assertEquals(NativeGalleryDeletionContract.Legacy, nativeGalleryDeletionContract(old))
        assertEquals(NativeGalleryDeletionContract.Gallery, nativeGalleryDeletionContract(current))
        assertNull(nativeGalleryDeletionContract(old + ("galleryRetirementVersion" to 1L)))
        assertNull(nativeGalleryDeletionContract(current - "galleryRetirementVersion"))
        assertNull(nativeGalleryDeletionContract(current + ("writerFenceVersion" to 1L)))
        assertNull(nativeGalleryDeletionContract(null))
    }

    @Test
    fun onlyExactReceiptBoundCompleteResponseIsAccepted() {
        val receipt = "a".repeat(64)
        val hash = MessageDigest.getInstance("SHA-256").digest(receipt.toByteArray(Charsets.US_ASCII))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val complete = "{\"status\":\"complete\",\"receiptSha256\":\"$hash\"}"
        fun accepts(value: String, status: Int = 200, type: String = "application/json", ownerReceipt: String = receipt) =
            nativeGalleryCompletionMatches(status, type, value.toByteArray(Charsets.US_ASCII), ownerReceipt)
        assertTrue(accepts(complete))
        assertFalse(accepts(complete.replace("complete", "pending")))
        assertFalse(accepts(complete, status = 503))
        assertFalse(accepts(complete, type = "text/plain"))
        assertFalse(accepts(complete, ownerReceipt = "b".repeat(64)))
        assertFalse(accepts(complete.dropLast(1) + ",\"extra\":true}"))
        assertFalse(accepts(complete + " "))
        assertFalse(accepts("a".repeat(257)))
    }
}
