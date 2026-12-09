package com.alroy.pointify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSourceRevisionTest {
    private val original = UpdatePreferences(
        channel = AppReleaseChannel.CUSTOM,
        customSource = "https://example.org/a",
        sourceRevision = "first"
    )

    @Test
    fun switchingAwayRejectsTheOldResultEvenAfterReturningToTheSameUrl() {
        val second = original.copy(customSource = "https://example.org/b")
            .savedAfter(original) { "second" }
        val returned = original.savedAfter(second) { "third" }

        assertFalse(second.isCurrentSource(original))
        assertFalse(returned.isCurrentSource(original))
        assertTrue(returned.isCurrentSource(returned))
    }

    @Test
    fun switchingChannelsAndBackRejectsTheOldCheck() {
        val stable = original.copy(channel = AppReleaseChannel.STABLE)
            .savedAfter(original) { "stable" }
        val returned = original.savedAfter(stable) { "custom-again" }

        assertFalse(stable.isCurrentSource(original))
        assertFalse(returned.isCurrentSource(original))
        assertTrue(returned.isCurrentSource(returned))
    }

    @Test
    fun changingNotificationOrNetworkPreferencesKeepsTheCurrentSourceCheck() {
        val saved = original.copy(notify = true, wifiOnly = false)
            .savedAfter(original) { error("Same source must keep its revision") }

        assertTrue(saved.isCurrentSource(original))
    }

    @Test
    fun factoryResetRevisionInvalidatesAPendingDefaultSourceCheck() {
        val default = UpdatePreferences()
        val reset = default.copy(sourceRevision = "after-reset")
        assertFalse(reset.isCurrentSource(default))
    }
}
