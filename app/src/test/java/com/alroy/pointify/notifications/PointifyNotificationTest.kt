package com.alroy.pointify.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PointifyNotificationTest {
    @Test
    fun usesStableDistinctIdsAndChannels() {
        val ids = PointifyNotification.entries
        assertEquals(ids.size, ids.map { it.channelId }.distinct().size)
        assertEquals(ids.size, ids.map { it.notificationId }.distinct().size)
        assertEquals("app_updates", PointifyNotification.APP_UPDATE.channelId)
        assertEquals(6302, PointifyNotification.APP_UPDATE.notificationId)
        assertEquals("adaptive_display_scaling", PointifyNotification.ADAPTIVE_SCALING.channelId)
        assertEquals(1301, PointifyNotification.ADAPTIVE_SCALING.notificationId)
        assertEquals("backup_restore", PointifyNotification.BACKUP_RESTORE.channelId)
        assertEquals(6303, PointifyNotification.BACKUP_RESTORE.notificationId)
        assertEquals("background_downloads", PointifyNotification.UPDATE_DOWNLOAD.channelId)
        assertEquals(6304, PointifyNotification.UPDATE_DOWNLOAD.notificationId)
    }

    @Test
    fun backupAlertsOnlyWhenOptedInAndNotVisible() {
        assertFalse(BackupRestoreNotice.shouldPost(enabled = false, foreground = true))
        assertFalse(BackupRestoreNotice.shouldPost(enabled = false, foreground = false))
        assertFalse(BackupRestoreNotice.shouldPost(enabled = true, foreground = true))
        assertTrue(BackupRestoreNotice.shouldPost(enabled = true, foreground = false))
    }
}
