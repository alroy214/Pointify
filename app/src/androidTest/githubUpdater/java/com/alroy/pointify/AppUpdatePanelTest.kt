package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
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
}
