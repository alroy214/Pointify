package com.alroy.pointify.notifications

import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class AnimationNotificationSettingsTest {
    @Test
    fun targetsTheExistingAnimationChannelOnly() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = animationNotificationSettingsIntent(context.packageName)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, intent.action)
        assertEquals(context.packageName, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals(
            PointifyNotification.ACTIVE_POINTER_ANIMATION.channelId,
            intent.getStringExtra(Settings.EXTRA_CHANNEL_ID)
        )
    }
}
