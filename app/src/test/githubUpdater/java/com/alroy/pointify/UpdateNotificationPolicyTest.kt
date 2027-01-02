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
    fun officialPreviewNotifiesOncePerNewBuildWithinTheSameVersion() {
        val preview = settings.copy(channel = AppReleaseChannel.PREVIEW)
        val first = latest.copy(apkVersionCode = 100783L, sha256 = "a".repeat(64))
        val second = first.copy(apkVersionCode = 100784L)
        assertEquals(
            first,
            UpdateNotificationPolicy.release(preview, preview, first.version, first, 100782L)
        )
        assertEquals(
            second,
            UpdateNotificationPolicy.release(preview, preview, first.version, second, 100783L)
        )
        assertNull(
            UpdateNotificationPolicy.release(preview, preview, first.version, first, 100783L)
        )
        assertNull(
            UpdateNotificationPolicy.release(preview, preview, first.version, first, 100784L)
        )
        assertNull(
            UpdateNotificationPolicy.release(
                preview,
                preview,
                first.version,
                first.copy(sha256 = null),
                100782L
            )
        )
        assertNull(UpdateNotificationPolicy.release(preview, preview, first.version, first))
        assertEquals(
            "official-preview|100783",
            UpdateNotificationPolicy.identity(preview, first, true)
        )
        assertEquals(
            "official-preview|100784",
            UpdateNotificationPolicy.identity(preview, second, true)
        )
        assertEquals(
            first.version.toString(),
            UpdateNotificationPolicy.identity(preview, first, false)
        )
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
    fun foregroundAcceptsCurrentNewReleaseWithoutLegacyPeriodicFlags() {
        val foreground = settings.copy(automatic = false, notify = false)
        assertEquals(
            latest,
            UpdateNotificationPolicy.foregroundRelease(foreground, foreground, installed, latest)
        )
        assertNull(
            UpdateNotificationPolicy.foregroundRelease(
                foreground,
                foreground.copy(sourceRevision = "changed"),
                installed,
                latest
            )
        )
        assertNull(
            UpdateNotificationPolicy.foregroundRelease(foreground, foreground, installed, null)
        )
        assertNull(
            UpdateNotificationPolicy.foregroundRelease(
                foreground,
                foreground,
                latest.version,
                latest
            )
        )
    }

    @Test
    fun foregroundOfficialPreviewNeedsNewCodeAndHashAndUsesDedupIdentity() {
        val preview = settings.copy(
            channel = AppReleaseChannel.PREVIEW,
            automatic = false,
            notify = false
        )
        val release = latest.copy(apkVersionCode = 100784L, sha256 = "a".repeat(64))
        assertEquals(
            release,
            UpdateNotificationPolicy.foregroundRelease(
                preview,
                preview,
                release.version,
                release,
                100783L
            )
        )
        assertNull(
            UpdateNotificationPolicy.foregroundRelease(
                preview,
                preview,
                release.version,
                release,
                100784L
            )
        )
        assertNull(
            UpdateNotificationPolicy.foregroundRelease(
                preview,
                preview,
                release.version,
                release.copy(sha256 = null),
                100783L
            )
        )
        assertEquals(
            "official-preview|100784",
            UpdateNotificationPolicy.identity(preview, release, true)
        )
        assertFalse(UpdateNotificationPolicy.canPost(true, true, true, true))
        assertFalse(UpdateNotificationPolicy.canPost(false, false, true, true))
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
