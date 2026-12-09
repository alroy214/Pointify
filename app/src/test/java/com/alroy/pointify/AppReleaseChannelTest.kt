package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppReleaseChannelTest {
    @Test
    fun channelsRejectDraftsAndOtherReleaseFamilies() {
        val stable = AppReleaseChannel.STABLE
        val preview = AppReleaseChannel.PREVIEW
        assertEquals("0.2.25", stable.version("v0.2.25", false, false).toString())
        assertEquals("0.2.26", preview.version("main-preview-v0.2.26", false, true).toString())
        assertNull(stable.version("v0.2.25", true, false))
        assertNull(stable.version("v0.2.25", false, true))
        assertNull(preview.version("main-preview-v0.2.26", false, false))
        assertNull(preview.version("pointify-pr-54-48109441942-1", false, true))
        assertNull(preview.version("enabler-v2", false, false))
        assertNull(preview.version("v0.2.25", false, false))
        assertNull(stable.version("main-preview-v0.2.26", false, true))
    }
}
