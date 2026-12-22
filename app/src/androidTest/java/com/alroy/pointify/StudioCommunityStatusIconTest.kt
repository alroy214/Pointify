package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableIntStateOf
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
            .getString(R.string.studio_community_check_status)
        var checks = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(R.string.library_community_share_verify) { checks++ }
            }
        }
        compose.onNodeWithContentDescription(label).assertIsDisplayed().performClick()
        compose.onNodeWithText(label).assertDoesNotExist()
        compose.onNodeWithTag("studio-community-not-on-server", useUnmergedTree = true)
            .assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, checks) }
    }

    @Test
    fun iconDistinguishesServerMarkerUploadVerifiedAbsenceAndLookup() {
        val label = mutableIntStateOf(R.string.library_community_hidden)
        compose.setContent {
            MaterialTheme { CommunityPublicationIcon(label.intValue) }
        }
        compose.onNodeWithTag("studio-community-on-server", useUnmergedTree = true)
            .assertIsDisplayed()
        compose.runOnIdle { label.intValue = R.string.library_community_publishing }
        compose.onNodeWithTag("studio-community-uploading", useUnmergedTree = true)
            .assertIsDisplayed()
        compose.runOnIdle { label.intValue = R.string.studio_community_not_on_server }
        compose.onNodeWithTag("studio-community-not-on-server", useUnmergedTree = true)
            .assertIsDisplayed()
        compose.runOnIdle { label.intValue = R.string.studio_community_checking }
        compose.onNodeWithTag("studio-community-checking", useUnmergedTree = true)
            .assertIsDisplayed()
        compose.onNodeWithTag("studio-community-uploading", useUnmergedTree = true)
            .assertDoesNotExist()
        // Local "not published" alone is not proof of absence from the server.
        compose.runOnIdle { label.intValue = R.string.studio_community_not_published }
        compose.onNodeWithTag("studio-community-not-on-server", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun verifiedServerActionHasItsOwnAccessibleLabel() {
        val title = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.studio_community_hide_action)
        var hides = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(
                    R.string.library_community_published,
                    R.string.studio_community_hide_action
                ) { hides++ }
            }
        }
        compose.onNodeWithContentDescription(title).assertIsDisplayed().performClick()
        compose.onNodeWithText(title).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, hides) }
    }

    @Test
    fun processingIconExposesCancelOnlyWhenSupplied() {
        val title = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.ui_cancel)
        var cancels = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(
                    R.string.library_community_publishing,
                    R.string.ui_cancel
                ) { cancels++ }
            }
        }
        compose.onNodeWithContentDescription(title).assertIsDisplayed().performClick()
        compose.onNodeWithTag("studio-community-uploading", useUnmergedTree = true)
            .assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, cancels) }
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
                    community = EditorCommunityIconContext()
                )
            }
        }
        compose.onNodeWithTag("studio-community-status").assertDoesNotExist()
    }
}
