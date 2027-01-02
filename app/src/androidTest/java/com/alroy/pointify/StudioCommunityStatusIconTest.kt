package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioCommunityStatusIconTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun unconfirmedStatusIsAccessibleWithoutVisibleTextAndCanBeChecked() {
        val label = text(R.string.studio_community_check_status)
        var checks = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(R.string.library_community_share_verify) { checks++ }
            }
        }
        compose.onNodeWithText(label).assertDoesNotExist()
        openHint()
        compose.onNodeWithText(text(R.string.editor_community_status_unknown)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, checks) }
        compose.onNodeWithText(label).performClick()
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
    fun compactStatusBadgeMirrorsWithoutChangingClickTarget() {
        val direction = mutableStateOf(LayoutDirection.Ltr)
        var actions = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                    CommunityPublicationIcon(R.string.studio_community_not_on_server) { actions++ }
                }
            }
        }
        val button = compose.onNodeWithTag("studio-community-status")
        val glyph = compose.onNodeWithTag("studio-community-glyph", useUnmergedTree = true)
        val badge = compose.onNodeWithTag("studio-community-not-on-server", useUnmergedTree = true)
        val ltrButton = button.fetchSemanticsNode().boundsInRoot
        val ltrGlyph = glyph.fetchSemanticsNode().boundsInRoot
        assertTrue(ltrButton.width > ltrGlyph.width)
        assertTrue(badge.fetchSemanticsNode().boundsInRoot.center.x > ltrGlyph.center.x)
        compose.runOnIdle { direction.value = LayoutDirection.Rtl }
        val rtlButton = button.fetchSemanticsNode().boundsInRoot
        val rtlGlyph = glyph.fetchSemanticsNode().boundsInRoot
        assertEquals(ltrButton.width, rtlButton.width, .5f)
        assertEquals(ltrButton.height, rtlButton.height, .5f)
        assertTrue(badge.fetchSemanticsNode().boundsInRoot.center.x < rtlGlyph.center.x)
        openHint()
        val hint = text(R.string.editor_community_hint_not_published)
        compose.onNodeWithText(hint).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, actions) }
    }

    @Test
    fun verifiedServerActionHasItsOwnAccessibleLabel() {
        val title = text(R.string.studio_community_hide_action)
        var hides = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(
                    R.string.library_community_published,
                    R.string.studio_community_hide_action,
                    onAction = { hides++ }
                )
            }
        }
        compose.onNodeWithText(title).assertDoesNotExist()
        openHint()
        compose.onNodeWithText(text(R.string.editor_community_hint_published)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, hides) }
        compose.onNodeWithText(title).performClick()
        compose.runOnIdle { assertEquals(1, hides) }
    }

    @Test
    fun processingIconExposesCancelOnlyWhenSupplied() {
        val title = text(R.string.editor_community_hint_cancel_upload)
        var cancels = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(
                    R.string.library_community_publishing,
                    R.string.ui_cancel,
                    onAction = { cancels++ }
                )
            }
        }
        openHint()
        compose.onNodeWithText(
            text(R.string.editor_community_cancel_upload_title)
        ).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.editor_community_hint_uploading)).assertDoesNotExist()
        compose.onNodeWithTag("studio-community-hint-continue").performClick()
        compose.onNodeWithTag("studio-community-hint").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, cancels) }
        openHint()
        compose.onNodeWithText(title).performClick()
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
                    community = EditorCommunityIconContext(publish = {})
                )
            }
        }
        compose.onNodeWithTag("studio-community-status").assertDoesNotExist()
    }

    @Test
    fun checkingAndHiddenHintsDoNotMisreportPublicState() {
        val label = mutableIntStateOf(R.string.studio_community_checking)
        var actions = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(label.intValue) { actions++ }
            }
        }
        openHint()
        compose.onNodeWithText(text(R.string.editor_community_hint_checking)).assertIsDisplayed()
        compose.onNodeWithTag("studio-community-hint-action").assertDoesNotExist()
        compose.runOnIdle { label.intValue = R.string.library_community_hidden }
        compose.onNodeWithTag("studio-community-hint").assertDoesNotExist()
        openHint()
        compose.onNodeWithText(text(R.string.library_community_hidden)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.editor_community_hint_published)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, actions) }
    }

    @Test
    fun serverDraftHintDoesNotClaimPublication() {
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(R.string.studio_community_on_server)
            }
        }
        openHint()
        compose.onNodeWithText(text(R.string.studio_community_on_server)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.editor_community_hint_published)).assertDoesNotExist()
    }

    @Test
    fun savedImportedDesignShowsDisabledStatusEvenWithAStaleAction() {
        val editor = StudioEditorState(StudioState()).apply { importImage("saved-image") }
        val saved = SavedPointer("saved", "Imported", PointerDesign(imageId = "saved-image"))
        compose.setContent {
            MaterialTheme {
                StudioEditorHistory(
                    profile = saved,
                    hasExpertReceipt = false,
                    editor = editor,
                    idle = true,
                    community = EditorCommunityIconContext(publish = {}),
                    savedImported = true
                )
            }
        }
        compose.onNodeWithTag("studio-community-status").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("studio-community-hint").assertDoesNotExist()
    }

    @Test
    fun unconfirmedResultDoesNotOfferPublishAgain() {
        var submissions = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(
                    R.string.library_community_share_verify,
                    R.string.library_community_publish,
                    onAction = { submissions++ }
                )
            }
        }
        openHint()
        compose.onNodeWithTag("studio-community-hint-action").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, submissions) }
    }

    @Test
    fun editorShareShowsShortUnknownStatusWithoutEnablingUpload() {
        compose.setContent {
            MaterialTheme {
                EditorShareMenu(
                    profile = null,
                    actions = DesignActions(emptySet(), true, {}, {}, {}),
                    shareImage = {},
                    communityStatus = R.string.library_community_share_verify
                )
            }
        }
        compose.onNodeWithTag("editor-share-menu").performClick()
        compose.onNodeWithText(text(R.string.editor_community_hint_unknown)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.library_community_share_verify)).assertDoesNotExist()
        compose.onNodeWithTag("publish-saved-design").assertIsNotEnabled()
        compose.onNodeWithTag("editor-share-image").assertIsDisplayed()
    }

    @Test
    fun originalCancelSurvivesAckButNewPublishedPopupDoesNotOfferIt() {
        val phase = mutableIntStateOf(R.string.library_community_publishing)
        var cancellations = 0
        var hides = 0
        compose.setContent {
            MaterialTheme {
                val uploading = phase.intValue == R.string.library_community_publishing
                val action = if (uploading) {
                    R.string.ui_cancel
                } else {
                    R.string.studio_community_hide_action
                }
                CommunityPublicationIcon(
                    phase.intValue,
                    action,
                    onAction = { if (uploading) cancellations++ else hides++ }
                )
            }
        }
        openHint()
        compose.runOnIdle { phase.intValue = R.string.library_community_published }
        compose.onNodeWithText(text(R.string.editor_community_hint_cancel_upload)).performClick()
        compose.runOnIdle {
            assertEquals(1, cancellations)
            assertEquals(0, hides)
        }
        openHint()
        val cancel = compose.onNodeWithText(text(R.string.editor_community_hint_cancel_upload))
        cancel.assertDoesNotExist()
        compose.onNodeWithText(text(R.string.studio_community_hide_action)).assertIsDisplayed()
    }

    @Test
    fun savedRegularAbsentOnServerOffersPublishOnlyAfterOpeningHint() {
        var publications = 0
        compose.setContent {
            MaterialTheme {
                CommunityPublicationIcon(
                    R.string.studio_community_not_on_server,
                    R.string.studio_community_publish_action,
                    onAction = { publications++ }
                )
            }
        }
        compose.onNodeWithTag("studio-community-not-on-server", useUnmergedTree = true)
            .assertIsDisplayed()
        openHint()
        val hint = text(R.string.editor_community_hint_not_published)
        compose.onNodeWithText(hint).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, publications) }
        val publish = text(R.string.studio_community_publish_action)
        compose.onNodeWithText(publish).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, publications) }
    }

    private fun openHint() {
        compose.onNodeWithTag("studio-community-status").assertIsDisplayed().performClick()
    }

    private fun text(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext
        .getString(id)
}
