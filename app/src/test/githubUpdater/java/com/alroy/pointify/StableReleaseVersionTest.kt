package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StableReleaseVersionTest {
    @Test
    fun comparesNumerically() {
        val old = requireNotNull(StableReleaseVersion.parse("0.2.9"))
        val newer = requireNotNull(StableReleaseVersion.parseTag("v0.2.10"))
        assertTrue(newer > old)
        assertEquals("0.2.10", newer.toString())
    }

    @Test
    fun rejectsOtherChannelsAndMalformedTags() {
        listOf(
            "enabler-v2",
            "pointify-pr-54-48109441942-1",
            "v0.2.26-preview",
            "v01.2.3",
            "v1.2.9999999999",
            "v1.2",
            "0.2.26"
        ).forEach { assertNull(StableReleaseVersion.parseTag(it)) }
    }
}
