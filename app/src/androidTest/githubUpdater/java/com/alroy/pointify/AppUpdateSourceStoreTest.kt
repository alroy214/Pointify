package com.alroy.pointify

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppUpdateSourceStoreTest {
    @Test
    fun lateResponseCannotPopulateCacheWhenReturningToTheSameSource() {
        val store = AppUpdateStore(ApplicationProvider.getApplicationContext())
        store.clear()
        try {
            val first = store.save(
                UpdatePreferences(
                    channel = AppReleaseChannel.CUSTOM,
                    customSource = "https://example.org/a"
                )
            )
            store.save(first.copy(customSource = "https://example.org/b"))
            val current = store.save(first)
            val release = AppRelease(
                requireNotNull(StableReleaseVersion.parse("0.2.50")),
                "Test release",
                "",
                "",
                512
            )
            val response = UpdateSnapshot(1L, listOf(release))

            store.recordIfCurrent(first, response)
            assertNull(store.snapshot(current))

            store.recordIfCurrent(current, response)
            assertEquals(response, store.snapshot(current))
        } finally {
            store.clear()
        }
    }
}
