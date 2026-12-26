package com.alroy.pointify

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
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
    fun homeMyDesignsHeaderOpensFullLocalLibrary() {
        val sectionTitle = compose.activity.getString(R.string.ui_my_designs)
        val header = hasText(sectionTitle) and hasClickAction()
        compose.waitUntil(15_000) { compose.onAllNodes(header).fetchSemanticsNodes().size == 1 }
        compose.onNode(header).performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("library-filter-MyDesigns").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("library-filter-MyDesigns").assertIsSelected()
        compose.onNodeWithTag("home-my-designs-expand").assertDoesNotExist()
    }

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

        // A new design has no saved-profile overflow; its Save as New action is inline.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("save-new-design").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("save-new-design")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        compose.onNodeWithTag("editor-overflow").assertDoesNotExist()
    }
}
