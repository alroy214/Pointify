package com.alroy.pointify

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudioNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun mainList(): SemanticsNodeInteraction {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("studio-main-scroll").fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithTag("studio-main-scroll")
    }

    private fun assertEndAtTop(scrollTag:String, endTag:String) {
        compose.waitForIdle()
        val viewport=compose.onNodeWithTag(scrollTag).fetchSemanticsNode().positionInRoot
        val end=compose.onNodeWithTag(endTag).fetchSemanticsNode().positionInRoot
        val offset=end.y-viewport.y
        val limit=with(compose.density) { 24.dp.toPx() }
        assertTrue("Last section offset was $offset px, expected <= $limit", offset >= -1f && offset <= limit)
    }

    @Test fun lastMainSectionCanReachTop() {
        mainList()
        compose.onNodeWithTag("nav-Settings").performClick()
        assertEndAtTop("studio-main-scroll","studio-main-end")
        compose.onNodeWithTag("nav-Settings").assertIsSelected()
    }

    @Test fun manualScrollCanReachSameLastSectionAnchor() {
        mainList().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f,100000f) }
        assertEndAtTop("studio-main-scroll","studio-main-end")
        compose.onNodeWithTag("nav-Settings").assertIsSelected()
    }

    @Test fun touchSwipesReachSettingsCardWithoutPreviousCardVisible() {
        val scroll=mainList()
        // Drag in the horizontal gutter so sliders never consume the gesture.
        // Repeated real pointer input must reach the same endpoint as the nav tap.
        repeat(10) {
            scroll.performTouchInput {
                swipe(Offset(8f,height*.85f),Offset(8f,height*.15f),durationMillis=350)
            }
            compose.waitForIdle()
        }
        assertEndAtTop("studio-main-scroll","studio-main-end")
        compose.onNodeWithTag("nav-Settings").assertIsSelected()
        // Verify the actual heading, not only the padded wrapper's geometry.
        val top=scroll.fetchSemanticsNode().positionInRoot.y
        val limit=with(compose.density) { 100.dp.toPx() }
        val heading=compose.onAllNodesWithText("Settings",useUnmergedTree=true)
            .fetchSemanticsNodes().firstOrNull { it.positionInRoot.y in top..(top+limit) }
        assertTrue("Settings heading must be at the top of the content viewport",heading!=null)
        compose.onNodeWithText("Click point").assertIsNotDisplayed()
    }

    private fun enterEditor() {
        mainList()
        compose.onNodeWithTag("nav-Editor").performClick()
        compose.onNodeWithContentDescription("Expand Customize").performClick()
        compose.waitForIdle()
    }

    @Test fun cleanEditorExitsWithoutConfirmationAndRetainsScroll() {
        enterEditor()
        compose.onNodeWithTag("studio-detail-scroll").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f,100000f) }
        assertEndAtTop("studio-detail-scroll","studio-detail-end")
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Unsaved changes").assertDoesNotExist()
        mainList().assertExists()
        enterEditor()
        assertEndAtTop("studio-detail-scroll","studio-detail-end")
    }

    private fun changeSize() {
        val slider=compose.onNodeWithContentDescription("Size")
        val previous=slider.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo].current
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(if(previous<40f) 48f else 24f) }
        compose.waitForIdle()
    }

    @Test fun dirtyEditorOnlyPromptsUntilDiscardOrSave() {
        enterEditor()
        changeSize()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Unsaved changes").assertIsDisplayed()
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Discard").performClick()
        mainList().assertExists()
        enterEditor()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Unsaved changes").assertDoesNotExist()
        enterEditor()
        changeSize()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Unsaved changes").assertIsDisplayed()
        compose.onAllNodesWithText("Save").filterToOne(hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("Name").performTextInput("Test pointer")
        compose.onAllNodesWithText("Save").filterToOne(hasAnyAncestor(isDialog())).performClick()
        mainList().assertExists()
        enterEditor()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Unsaved changes").assertDoesNotExist()
        mainList().assertExists()
    }

    @Test fun eachStageAlignsWithViewport() {
        val scroll=mainList()
        listOf("Home","Library","Editor","Settings").forEach { stage ->
            compose.onNodeWithTag("nav-"+stage).performClick()
            assertEndAtTop("studio-main-scroll",if(stage=="Settings") "studio-main-end" else "stage-"+stage)
            compose.onNodeWithTag("nav-"+stage).assertIsSelected()
        }
    }

    @Test fun expandedSettingsLastSectionCanReachTop() {
        mainList()
        compose.onNodeWithTag("nav-Settings").performClick()
        compose.onNodeWithContentDescription("Expand Settings").performClick()
        compose.onNodeWithTag("studio-detail-scroll")
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f,100000f) }
        assertEndAtTop("studio-detail-scroll","studio-detail-end")
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Unsaved changes").assertDoesNotExist()
        mainList().assertExists()
    }
}
