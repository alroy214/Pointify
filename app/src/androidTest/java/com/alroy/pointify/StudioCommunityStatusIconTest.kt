package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.StudioState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StudioCommunityStatusIconTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun unconfirmedStatusIsAccessibleWithoutVisibleTextAndCanBeChecked() {
        val label = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.library_community_share_verify)
        var checks = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(R.string.library_community_share_verify) { checks++ }
            }
        }
        compose.onNodeWithContentDescription(label).assertIsDisplayed().performClick()
        compose.onNodeWithText(label).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, checks) }
    }

    @Test
    fun importedDraftWithoutPublicationActionDoesNotShowStatus() {
        val editor = StudioEditorState(StudioState()).apply { importImage("unshared-image") }
        compose.setContent {
            MaterialTheme {
                StudioEditorHistory(
                    profile = null,
                    hasExpertReceipt = false,
                    editor = editor,
                    idle = true,
                    knownCommunityStatus = null,
                    hasNewShareAction = false
                )
            }
        }
        compose.onNodeWithTag("studio-community-status").assertDoesNotExist()
    }
}
