package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CustomUpdateSourceTest {
    @Test
    fun acceptsPublicHttpsManifest() {
        val url = "https://example.org/updates.json"
        assertEquals(url, CustomUpdateSource.validate(" $url "))
    }

    @Test
    fun rejectsInvalidOrCredentialBearingLinks() {
        listOf(
            "",
            "http://example.org/updates.json",
            "file:///data/updates.json",
            "https://user:pass@example.org/updates.json",
            "https://example.org/updates.json?token=secret",
            "https://example.org/updates.json#fragment",
            "https:///updates.json"
        ).forEach { assertNull(CustomUpdateSource.validate(it)) }
    }

    @Test
    fun customDoesNotMatchOfficialTags() {
        assertNull(AppReleaseChannel.CUSTOM.version("v0.2.25", false, false))
        assertNull(AppReleaseChannel.CUSTOM.version("main-preview-v0.2.26", false, true))
    }
}
