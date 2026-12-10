package com.alroy.pointify.notifications

import org.junit.Assert.assertEquals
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
    }
}
