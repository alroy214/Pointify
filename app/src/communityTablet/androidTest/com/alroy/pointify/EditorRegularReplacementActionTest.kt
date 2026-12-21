package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Actual editor callback routing with an in-memory fixture. Never creates a Firebase host. */
class EditorRegularReplacementActionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun savedEditorUpdateInvokesOnlyExistingSlotAndHasNoCreateFallback() {
        val original = PointerDesign()
        val edited = original.copy(sizeDp = 40f)
        val current = mutableStateOf(original)
        val eligible = mutableStateOf(false)
        val proof = mutableListOf<Pair<String, PointerDesign>>()
        val exactSlot = "local-fixture-existing-slot"
        val failCreate = { error("Existing linked cursor must never use a new publication") }
        val editor = SavedPointer("fixture-local", "Fixture cursor", edited, createdLocally = true)

        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StudioCustomizeScreen(
                        draft = edited,
                        images = LocalImages(LocalContext.current),
                        wide = false,
                        anchor = { Modifier },
                        profile = editor,
                        hasSavedDesign = true,
                        actions = DesignActions(
                            setOf(editor.id), true, {}, {}, {}, publish = { failCreate() }
                        ),
                        canApply = false,
                        previewSeconds = 0,
                        reset = {},
                        edit = {},
                        save = {},
                        saveNew = {},
                        apply = {},
                        preview = {},
                        cancelPreview = {},
                        importImage = {},
                        importDesign = {},
                        shareImage = {},
                        exportImage = {},
                        publishDraft = { failCreate() },
                        communityStatus = R.string.studio_community_published_local_edits,
                        vectorCommunityState = StudioEditorCommunityState(
                            R.string.studio_community_published_local_edits,
                            action = if (eligible.value) {
                                {
                                    proof += exactSlot to edited
                                    current.value = edited
                                    eligible.value = false
                                }
                            } else {
                                null
                            },
                            actionLabel = R.string.studio_community_update_action
                        ),
                        displayScaling = {}
                    )
                }
            }
        }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val update = compose.onNodeWithTag("publish-saved-design")
        openShare()
        update.assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("editor-share-image").performClick()
        compose.runOnIdle {
            assertEquals(original, current.value)
            assertEquals(emptyList<Pair<String, PointerDesign>>(), proof)
            eligible.value = true
        }
        openShare()
        compose.onNodeWithText(context.getString(R.string.studio_community_update_action))
            .assertIsDisplayed()
        update.performClick()
        compose.runOnIdle {
            assertEquals(listOf(exactSlot to edited), proof)
            assertEquals(edited, current.value)
        }
        openShare()
        update.assertIsDisplayed().assertIsNotEnabled()
    }

    private fun openShare() {
        compose.onNodeWithTag("editor-share-menu").performScrollTo().performClick()
    }
}
