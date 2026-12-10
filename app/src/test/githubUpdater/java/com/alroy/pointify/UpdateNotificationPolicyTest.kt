package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateNotificationPolicyTest {
    private val settings = UpdatePreferences(
        automatic = true,
        notify = true,
        sourceRevision = "current"
    )
    private val installed = StableReleaseVersion(0, 2, 25)
    private val latest = AppRelease(StableReleaseVersion(0, 2, 26), "", "", "", 1L)

    @Test
    fun requiresCurrentSettingsOptInAndNewerVersion() {
        assertEquals(
            latest,
            UpdateNotificationPolicy.release(settings, settings, installed, latest)
        )
        val blocked = listOf(
            settings.copy(automatic = false),
            settings.copy(notify = false),
            settings.copy(sourceRevision = "new"),
            settings.copy(channel = AppReleaseChannel.PREVIEW)
        )
        blocked.forEach {
            assertNull(UpdateNotificationPolicy.release(settings, it, installed, latest))
        }
        assertNull(UpdateNotificationPolicy.release(settings, settings, latest.version, latest))
        assertNull(UpdateNotificationPolicy.release(settings, settings, null, latest))
        assertNull(UpdateNotificationPolicy.release(settings, settings, installed, null))
    }

    @Test
    fun clearsNotificationWhenDisabledOrWhenSourceChanges() {
        assertFalse(UpdateNotificationPolicy.shouldClear(settings, settings))
        assertFalse(UpdateNotificationPolicy.shouldClear(settings, settings.copy(wifiOnly = false)))
        assertTrue(UpdateNotificationPolicy.shouldClear(settings, settings.copy(automatic = false)))
        assertTrue(UpdateNotificationPolicy.shouldClear(settings, settings.copy(notify = false)))
        assertTrue(
            UpdateNotificationPolicy.shouldClear(settings, settings.copy(sourceRevision = "new"))
        )
    }

    @Test
    fun doesNotApplyPermissionResultToMissingOrChangedRequest() {
        val pending = settings.copy(notify = false)
        assertEquals(settings, UpdateNotificationPolicy.afterPermission(pending, pending, true))
        assertEquals(pending, UpdateNotificationPolicy.afterPermission(pending, pending, false))
        assertNull(UpdateNotificationPolicy.afterPermission(null, pending, true))
        assertNull(
            UpdateNotificationPolicy.afterPermission(
                pending,
                pending.copy(automatic = false),
                true
            )
        )
        assertNull(
            UpdateNotificationPolicy.afterPermission(
                pending,
                pending.copy(sourceRevision = "new"),
                true
            )
        )
    }

    @Test
    fun honorsPermissionAppAndChannelWithoutSuppressingNextEligibleCheck() {
        assertTrue(UpdateNotificationPolicy.canPost(false, true, true, true))
        assertFalse(UpdateNotificationPolicy.canPost(true, true, true, true))
        assertFalse(UpdateNotificationPolicy.canPost(false, false, true, true))
        assertFalse(UpdateNotificationPolicy.canPost(false, true, false, true))
        assertFalse(UpdateNotificationPolicy.canPost(false, true, true, false))
    }
}
