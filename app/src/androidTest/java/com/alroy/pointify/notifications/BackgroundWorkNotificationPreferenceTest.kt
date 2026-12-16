package com.alroy.pointify.notifications

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class BackgroundWorkNotificationPreferenceTest {
    @Test
    fun declineCarriesAcrossSettingsEntriesAndSuppressesAllFutureFirstUseOffers() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val key = "work-notice-test-${UUID.randomUUID()}"
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) =
                base.getSharedPreferences(key, mode)
        }
        try {
            assertEquals(
                BackgroundWorkNoticeChoice.NOT_ASKED,
                BackgroundWorkNotifications.choice(context)
            )
            assertFalse(BackgroundWorkNotifications.enabled(context))

            BackgroundWorkNotifications.offer(context, BackgroundWorkKind.DOWNLOAD)
            BackgroundWorkNotifications.offer(context, BackgroundWorkKind.ANIMATION)
            assertEquals(BackgroundWorkKind.DOWNLOAD, BackgroundWorkNotifications.offerState.value)

            BackgroundWorkNotifications.dismissOffer(BackgroundWorkKind.ANIMATION)
            assertEquals(BackgroundWorkKind.DOWNLOAD, BackgroundWorkNotifications.offerState.value)
            BackgroundWorkNotifications.dismissOffer(BackgroundWorkKind.DOWNLOAD)
            assertNull(BackgroundWorkNotifications.offerState.value)
            assertEquals(
                BackgroundWorkNoticeChoice.NOT_ASKED,
                BackgroundWorkNotifications.choice(context)
            )
            BackgroundWorkNotifications.offer(context, BackgroundWorkKind.DISPLAY_SIZE)
            assertEquals(
                BackgroundWorkKind.DISPLAY_SIZE,
                BackgroundWorkNotifications.offerState.value
            )

            assertFalse(BackgroundWorkNotifications.choose(context, enabled = false))
            assertEquals(
                BackgroundWorkNoticeChoice.OFF,
                BackgroundWorkNotifications.choice(context)
            )
            for (kind in BackgroundWorkKind.entries) {
                BackgroundWorkNotifications.offer(context, kind)
            }
            assertNull(BackgroundWorkNotifications.offerState.value)
        } finally {
            BackgroundWorkNotifications.choose(context, enabled = false)
            base.deleteSharedPreferences(key)
        }
    }
}
