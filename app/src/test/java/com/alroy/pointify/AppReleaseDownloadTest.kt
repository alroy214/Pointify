package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppReleaseDownloadTest {
    @Test
    fun officialUrlsAreChannelSpecific() {
        val version = requireNotNull(StableReleaseVersion.parse("0.2.28"))
        val release = AppRelease(version, "", "", "", 123)
        assertEquals(
            "https://github.com/alroy214/Pointify/releases/download/v0.2.28/Pointify.0.2.28.apk",
            release.downloadUrl(AppReleaseChannel.STABLE)
        )
        assertTrue(
            release.downloadUrl(AppReleaseChannel.PREVIEW).contains("/main-preview-v0.2.28/")
        )
    }

    @Test
    fun automaticChecksAreOptIn() {
        val settings = UpdatePreferences()
        assertEquals(AppReleaseChannel.STABLE, settings.channel)
        assertEquals(UpdateFrequency.DAILY, settings.frequency)
        assertTrue(settings.wifiOnly && !settings.automatic && !settings.notify)
    }
}
