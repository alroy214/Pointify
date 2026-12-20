package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularHidePublicationWritesTest {
    @Test
    fun firstPublicationReceiptsDoNotChangeLegacyHideByDefault() {
        assertFalse(shouldUseRegularHideReceipt(isPreview = true, publicationReceiptsEnabled = true))
        assertFalse(shouldUseRegularHideReceipt(true, true, false))
    }

    @Test
    fun explicitHideOptInRequiresPreviewAndPublicationReceipts() {
        assertFalse(shouldUseRegularHideReceipt(true, false, true))
        assertFalse(shouldUseRegularHideReceipt(false, true, true))
        assertTrue(shouldUseRegularHideReceipt(true, true, true))
    }

    @Test
    fun exactHideWriteRetainsOriginalRevisionAndUsesNewServerTime() {
        val publishedAt = Any()
        val hideTime = Any()
        val publication = "b".repeat(64)
        val writes = regularHidePublicationWrites("synthetic_1", publication, publishedAt, hideTime)

        assertEquals(mapOf("status" to "hidden", "updatedAt" to hideTime), writes.marker)
        assertEquals(
            mapOf(
                "schema" to 1,
                "designId" to "synthetic_1",
                "publicationOperationId" to publication,
                "publishedAt" to publishedAt,
                "committedAt" to hideTime,
                "action" to "hide"
            ),
            writes.receipt
        )
        assertSame(publishedAt, writes.receipt["publishedAt"])
        assertSame(hideTime, writes.receipt["committedAt"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun arbitraryDocumentPathIsNotAValidPublicationId() {
        regularHidePublicationWrites("synthetic_1", "invalid/path", Any(), Any())
    }
}
