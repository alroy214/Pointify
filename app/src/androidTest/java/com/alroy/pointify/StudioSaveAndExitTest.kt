package com.alroy.pointify

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudioSaveAndExitTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun mainList(): SemanticsNodeInteraction {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("studio-main-scroll").fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithTag("studio-main-scroll")
    }

    private fun select(stage: String) {
        val tag = "nav-" + stage
        // The main list can reappear before the Glass navigation bar after leaving a detail.
        // Wait for the actual action target rather than injecting into a transitional tree.
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(
                hasTestTag(tag) and isSelected()
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private fun enterEditor() {
        mainList()
        select("Editor")
        compose.onNodeWithContentDescription("Expand Customize").performScrollTo().performClick()
        compose.onNodeWithTag("studio-detail-scroll").assertExists()
    }

    private fun changeSize() {
        val size = hasContentDescription("Size") and
            hasAnyAncestor(hasTestTag("studio-detail-scroll"))
        compose.waitUntil(10_000) {
            compose.onAllNodes(size).fetchSemanticsNodes().size == 1
        }
        val slider = compose.onNode(size).performScrollTo()
        val previous = slider.fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current
        slider.performSemanticsAction(SemanticsActions.SetProgress) {
            it(
                if (previous <
                    40f
                ) {
                    48f
                } else {
                    24f
                }
            )
        }
        compose.waitForIdle()
    }

    private fun reopenSavedDesign(name: String) {
        select("Library")
        val myDesigns = hasText(compose.activity.getString(R.string.ui_my_designs)) and
            hasAnyAncestor(hasTestTag("stage-Library"))
        compose.onNode(myDesigns).performScrollTo().assertIsDisplayed().performClick()
        val description = compose.activity.getString(R.string.a11y_choose_design, name)
        val choice = hasContentDescription(description) and
            hasAnyAncestor(hasTestTag("studio-detail-scroll"))
        compose.waitUntil(10_000) {
            compose.onAllNodes(choice).fetchSemanticsNodes().size == 1
        }
        val target = compose.onNode(choice).performScrollTo()
        val viewport = compose.onNodeWithTag("studio-detail-scroll")
        val bounds = viewport.fetchSemanticsNode()
        val tile = target.fetchSemanticsNode()
        val offset = (tile.positionInRoot.y + tile.size.height / 2f) -
            (bounds.positionInRoot.y + bounds.size.height / 2f)
        viewport.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, offset) }
        compose.waitForIdle()
        target.assertIsDisplayed().assertIsEnabled().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("save-design").fetchSemanticsNodes().size == 1
        }
    }

    @Test fun saveAndLeaveNamesNewDesignAndUpdatesTheSameProfile() {
        lateinit var model: StudioViewModel
        compose.activityRule.scenario.onActivity {
            model = ViewModelProvider(it)[StudioViewModel::class.java]
        }
        enterEditor()
        changeSize()
        val action = compose.onNodeWithTag("save-and-leave-editor")
        val back = compose.onNodeWithTag("studio-back")
        back.performClick()
        action.performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("studio-detail-scroll").assertIsDisplayed()

        back.performClick()
        action.performClick()
        compose.onNodeWithTag("design-name").performTextInput("Save exit pointer")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("design-name").assertTextContains("Save exit pointer")
        compose.onAllNodesWithText("Save").filterToOne(hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(10_000) {
            model.state.value?.saved?.any { it.name == "Save exit pointer" } == true
        }
        mainList().assertIsDisplayed()
        val profiles = checkNotNull(model.state.value).saved
        val original = profiles.single { it.name == "Save exit pointer" }

        reopenSavedDesign(original.name)
        compose.onNodeWithTag("studio-detail-scroll").assertIsDisplayed()
        changeSize()
        back.performClick()
        action.performClick()
        compose.waitUntil(10_000) {
            model.state.value?.saved?.any {
                it.id == original.id && it.design != original.design
            } == true
        }
        mainList().assertIsDisplayed()
        compose.onNodeWithTag("design-name").assertDoesNotExist()
        assertEquals(
            profiles.map { it.id }.toSet(),
            checkNotNull(model.state.value).saved.map { it.id }.toSet()
        )
    }
}
