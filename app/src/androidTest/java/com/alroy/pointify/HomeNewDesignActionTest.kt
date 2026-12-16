package com.alroy.pointify

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Rule
import org.junit.Test

class HomeNewDesignActionTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun homeMyDesignsOpensTheExistingNewDesignEditor() {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("home-library-edit-new").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("home-library-edit-new")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()

        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("editor-overflow").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("save-new-design").assertIsDisplayed()
    }
}
