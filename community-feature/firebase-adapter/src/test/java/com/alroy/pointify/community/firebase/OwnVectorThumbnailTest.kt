package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnVectorThumbnailTest {
    @Test
    fun readsValidatedVectorButFailsClosedForMalformedOrLegacyImageRows() {
        val candidate = CommunityPointer("Arrow", -1, -16777216, 28.0, 1.5, 1.0, 0.16, 0.12)
        assertEquals(candidate, ownVectorThumbnail({ false }) { candidate })
        assertNull(ownVectorThumbnail({ false }) { throw IllegalArgumentException("malformed pointer") })
        var unexpectedReads = 0
        assertNull(ownVectorThumbnail({ null }) { unexpectedReads++; candidate })
        assertNull(ownVectorThumbnail({ true }) { unexpectedReads++; candidate })
        assertNull(ownVectorThumbnail({ error("Wrong encoded media type") }) { unexpectedReads++; candidate })
        assertEquals(0, unexpectedReads)
    }
}
