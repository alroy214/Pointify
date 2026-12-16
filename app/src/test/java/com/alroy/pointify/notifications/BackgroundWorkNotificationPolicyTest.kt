package com.alroy.pointify.notifications

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundWorkNotificationPolicyTest {
    @Test
    fun permissionRequestRequiresExplicitOptInAndCanHappenOnlyOnce() {
        assertFalse(needsBackgroundWorkPermission(false, true, false, false))
        assertTrue(needsBackgroundWorkPermission(true, true, false, false))
        assertFalse(needsBackgroundWorkPermission(true, true, false, true))
        assertFalse(needsBackgroundWorkPermission(true, true, true, false))
        assertFalse(needsBackgroundWorkPermission(true, false, false, false))
    }
}
