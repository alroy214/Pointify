package com.alroy.pointify

import android.Manifest
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AppUpdatePanelTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun threeChannelsAndCustomUrlStayInOneInlinePanel() {
        val store = AppUpdateStore(ApplicationProvider.getApplicationContext())
        store.clear()
        try {
            compose.setContent { MaterialTheme { AppUpdateControls() } }
            compose.onNodeWithTag("update-channel-STABLE").assertIsDisplayed()
            compose.onNodeWithTag("update-channel-PREVIEW").assertIsDisplayed()
            compose.onNodeWithTag("update-channel-CUSTOM").assertIsDisplayed()
            compose.onNodeWithTag("update-source-url").assertDoesNotExist()
            compose.onNodeWithTag("update-installed-version").assertIsDisplayed()
            compose.onNodeWithTag("update-check").assertIsEnabled()
            compose.onNodeWithTag("update-install").assertDoesNotExist()
            compose.onNodeWithTag("update-channel-CUSTOM").performClick()
            compose.onNodeWithTag("update-source-url").assertIsDisplayed()
            compose.onNodeWithTag("update-check").assertIsNotEnabled()
            compose.onNodeWithTag("update-source-url")
                .performTextInput("https://example.org/releases.json")
            compose.onNodeWithTag("update-check").assertIsEnabled()
            compose.onNodeWithTag("update-channel-PREVIEW").performClick()
            compose.onNodeWithTag("update-source-url").assertDoesNotExist()
            compose.onNodeWithTag("update-check").assertIsEnabled()
            compose.onNode(isDialog()).assertDoesNotExist()
        } finally {
            store.clear()
        }
    }

    @Test
    fun openPanelReflectsRecordedResultsAndPersistsCheckboxWithoutPermissionRequest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AppUpdateStore(context)
        val previousOptIn = ForegroundUpdateChecks.enabled(context)
        val permission = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
        store.clear()
        ForegroundUpdateChecks.setEnabled(context, false)
        val shown = mutableStateOf(true)
        try {
            compose.setContent {
                MaterialTheme {
                    if (shown.value) AppUpdateControls()
                }
            }
            compose.onNodeWithTag("update-auto-check").assertIsOff().performClick()
            compose.onNodeWithTag("update-auto-check").assertIsOn()
            assertTrue(ForegroundUpdateChecks.enabled(context))
            assertEquals(
                permission,
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            )
            compose.runOnIdle { shown.value = false }
            compose.onNodeWithTag("update-auto-check").assertDoesNotExist()
            compose.runOnIdle { shown.value = true }
            compose.onNodeWithTag("update-auto-check").assertIsOn().performClick()
            compose.onNodeWithTag("update-auto-check").assertIsOff()
            compose.onNodeWithTag("update-channel-PREVIEW").performClick()
            compose.onNodeWithTag("update-install").assertDoesNotExist()
            val current = store.settings()
            val release = AppRelease(
                StableReleaseVersion(999, 0, 0),
                "Synthetic preview",
                "",
                "",
                1L,
                sha256 = "a".repeat(64),
                apkVersionCode = 999999999L
            )
            compose.runOnIdle {
                store.recordIfCurrent(
                    current.copy(sourceRevision = "stale"),
                    UpdateSnapshot(1L, listOf(release))
                )
            }
            compose.onNodeWithTag("update-install").assertDoesNotExist()
            compose.runOnIdle {
                store.recordIfCurrent(current, UpdateSnapshot(2L, listOf(release)))
            }
            compose.onNodeWithTag("update-install").assertIsEnabled()
            compose.onNodeWithTag("update-install-ready").assertDoesNotExist()
            compose.runOnIdle { store.recordIfCurrent(current, UpdateSnapshot(3L, emptyList())) }
            compose.onNodeWithTag("update-install").assertDoesNotExist()
            compose.onNodeWithTag("update-check").assertIsEnabled()
            compose.onNode(isDialog()).assertDoesNotExist()
        } finally {
            store.clear()
            ForegroundUpdateChecks.setEnabled(context, previousOptIn)
        }
    }
}
