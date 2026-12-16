package com.alroy.pointify.community

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PublicationDraftTest {
    private val valid = PublicationDraft(
        source = LocalPublicationSource("local-1", "Arrow"),
        title = "  Blue arrow  ",
        confirmedPublic = true,
    )

    @Test
    fun explicitConsentAndSourceAreRequired() {
        assertNull(publicationRequest(valid.copy(confirmedPublic = false)))
        assertNull(publicationRequest(valid.copy(source = null)))
    }

    @Test
    fun requestContainsOnlyChosenIdentityAndPublicMetadata() {
        assertEquals(PublicationRequest("local-1", "Blue arrow", "", CommunityCategory.OTHER),
            publicationRequest(valid))
    }

    @Test
    fun invalidMetadataIsRejected() {
        assertNull(publicationRequest(valid.copy(title = " ")))
        assertNull(publicationRequest(valid.copy(title = "x".repeat(41))))
        assertNull(publicationRequest(valid.copy(description = "x".repeat(281))))
        assertNull(publicationRequest(valid.copy(title = "a\u0000b")))
        assertNull(publicationRequest(valid.copy(title = "a\u202eb")))
    }
}
