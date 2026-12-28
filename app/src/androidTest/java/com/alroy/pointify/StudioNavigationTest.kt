package com.alroy.pointify

import android.os.Looper
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.StudioState
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class StudioNavigationTest : StudioCommunityNavigationChecks() {
    private fun range(tag: String) = compose.onNodeWithTag(
        tag
    ).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]

    private fun scrollPosition(tag: String) = range(tag).value()

    private fun assertNaturalBottom(scrollTag: String, endTag: String) {
        compose.waitForIdle()
        val extent = range(scrollTag)
        val scroll = compose.onNodeWithTag(scrollTag).fetchSemanticsNode()
        val end = compose.onNodeWithTag(endTag).fetchSemanticsNode()
        val gap =
            scroll.positionInRoot.y + scroll.size.height - end.positionInRoot.y - end.size.height
        val limit = with(compose.density) { 24.dp.toPx() }
        assertEquals("Scroll must reach its natural maximum", extent.maxValue(), extent.value(), 2f)
        if (extent.maxValue() > 0f) {
            assertTrue("Artificial space after final content: $gap px", gap >= -2f && gap <= limit)
        }
    }

    private fun scrollToBottom(tag: String) {
        val extent = range(tag)
        if (extent.maxValue() > extent.value() + 1f) {
            compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.ScrollBy) {
                it(0f, 100000f)
            }
        }
        compose.waitForIdle()
    }

    @Test fun settingsToPointersReturnsToTheSameAnchor() {
        mainList()
        select("Library")
        val expected = scrollPosition("studio-main-scroll")
        select("Settings")
        assertTrue(scrollPosition("studio-main-scroll") > expected)
        select("Library")
        assertEquals(expected, scrollPosition("studio-main-scroll"), 2f)
    }

    @Test fun communityBackRestoresHomeButSelectingPointersTargetsThePointersAnchor() {
        mainList()
        if (!COMMUNITY_TABLET_ENABLED) return
        select("Library")
        val pointers = scrollPosition("studio-main-scroll")
        select("Settings")
        val savedHome = scrollPosition("studio-main-scroll")
        assertTrue(savedHome > pointers)
        compose.onNodeWithTag("nav-Community").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithTag("community-offline-demo").assertIsDisplayed()
        compose.onNodeWithTag("studio-back").performClick()
        mainList()
        compose.waitForIdle()
        assertEquals(savedHome, scrollPosition("studio-main-scroll"), 2f)

        compose.onNodeWithTag("nav-Community").performSemanticsAction(SemanticsActions.OnLongClick)
        select("Library")
        mainList()
        compose.onNodeWithTag("studio-home-positioning").assertDoesNotExist()
        assertEquals(pointers, scrollPosition("studio-main-scroll"), 2f)
    }

    @Test fun settingsDetailToPointersSettlesAtTheSameAnchor() {
        mainList()
        select("Library")
        val pointers = scrollPosition("studio-main-scroll")
        select("Settings")
        assertTrue(scrollPosition("studio-main-scroll") > pointers)
        compose.onNodeWithTag("nav-Settings").performTouchInput { doubleClick() }
        compose.waitForIdle()
        compose.onNodeWithTag("studio-back").assertIsDisplayed()
        compose.onNodeWithTag("studio-main-scroll").assertDoesNotExist()

        // Invoke the single-tap action without mixing it with the preceding double-tap gesture.
        compose.onNodeWithTag("nav-Library").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        mainList().assertIsDisplayed()
        compose.onNodeWithTag("nav-Library").assertIsSelected()
        assertEquals(pointers, scrollPosition("studio-main-scroll"), 2f)

        if (COMMUNITY_TABLET_ENABLED) {
            select("Community")
            mainList().assertIsDisplayed()
            compose.onNodeWithTag("home-community-showcase").assertIsDisplayed()
            compose.onNodeWithTag(
                "nav-Community"
            ).performSemanticsAction(SemanticsActions.OnLongClick)
            compose.onNodeWithTag("studio-back").assertIsDisplayed()
            compose.onNodeWithTag("studio-main-scroll").assertDoesNotExist()
        }
    }

    @Test fun settingsNavigationReachesNaturalContentEnd() {
        mainList()
        select("Settings")
        assertNaturalBottom("studio-main-scroll", "studio-main-end")
    }

    @Test fun manualScrollReachesSameNaturalEnd() {
        mainList()
        scrollToBottom("studio-main-scroll")
        assertNaturalBottom("studio-main-scroll", "studio-main-end")
        compose.onNodeWithTag("nav-Settings").assertIsSelected()
    }

    @Test fun actualTouchSwipesReachNaturalEnd() {
        val scroll = mainList()
        repeat(12) {
            scroll.performTouchInput {
                swipe(Offset(8f, height * .85f), Offset(8f, height * .15f), durationMillis = 350)
            }
            compose.waitForIdle()
        }
        assertNaturalBottom("studio-main-scroll", "studio-main-end")
        compose.onNodeWithTag("nav-Settings").assertIsSelected()
    }

    private fun editorMenuLabel(resId: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(resId)

    private fun enterEditor() {
        mainList()
        select("Editor")
        compose.onNodeWithContentDescription("Expand Customize").performScrollTo().performClick()
        compose.onNodeWithTag("studio-detail-scroll").assertExists()
    }

    @Test fun imageActionsStayAvailableAndSavedFileActionsStayHiddenWithoutAProfile() {
        enterEditor()
        compose.onNodeWithTag("editor-share-menu").performScrollTo().performClick()
        compose.onNodeWithTag("editor-share-image")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertTextEquals(editorMenuLabel(R.string.editor_share_image))
        compose.onNodeWithTag("editor-share").assertDoesNotExist()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("editor-export-menu").performScrollTo().performClick()
        compose.onNodeWithTag("editor-export-image")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertTextEquals(editorMenuLabel(R.string.editor_download_image))
        compose.onNodeWithTag("editor-export").assertDoesNotExist()
    }

    @Test fun cleanEditorExitsWithoutConfirmationAndRestoresScroll() {
        mainList()
        select("Editor")
        val expand = compose.onNodeWithContentDescription("Expand Customize")
        expand.performScrollTo()
        val mainPosition = scrollPosition("studio-main-scroll")
        expand.performClick()
        scrollToBottom("studio-detail-scroll")
        assertNaturalBottom("studio-detail-scroll", "studio-detail-end")
        val editorPosition = scrollPosition("studio-detail-scroll")
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertDoesNotExist()
        mainList()
        assertEquals(mainPosition, scrollPosition("studio-main-scroll"), 2f)
        expand.performClick()
        compose.waitForIdle()
        assertEquals(editorPosition, scrollPosition("studio-detail-scroll"), 2f)
    }

    private fun changeSize() {
        val slider = compose.onNodeWithContentDescription("Size").performScrollTo()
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

    @Test fun dirtyEditorPromptsUntilSaved() {
        mainList()
        val homeLabel = compose.onNodeWithTag(
            "home-preview-label"
        ).fetchSemanticsNode().config[SemanticsProperties.Text]
        compose.onNodeWithTag("home-preview").assertDoesNotExist()
        chooseSuggestedDesign()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertDoesNotExist()
        mainList()
        assertEquals(
            homeLabel,
            compose.onNodeWithTag(
                "home-preview-label"
            ).fetchSemanticsNode().config[SemanticsProperties.Text]
        )
        chooseSuggestedDesign()
        compose.onNodeWithTag("save-design").assertDoesNotExist()
        compose.onNodeWithTag("save-new-design").assertExists()
        compose.onNodeWithTag("editor-import").assertIsEnabled()
        compose.onNodeWithTag("editor-export").assertDoesNotExist()
        compose.onNodeWithTag("editor-share").assertDoesNotExist()
        compose.onNodeWithTag("editor-remove").assertDoesNotExist()
        changeSize()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertIsDisplayed()
        compose.onNodeWithText("Stay here").performClick()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave").performClick()
        mainList()
        assertEquals(
            homeLabel,
            compose.onNodeWithTag(
                "home-preview-label"
            ).fetchSemanticsNode().config[SemanticsProperties.Text]
        )
        enterEditor()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertDoesNotExist()
        saveAndUpdateDesigns()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertDoesNotExist()
        mainList()
        assertEquals(
            homeLabel,
            compose.onNodeWithTag(
                "home-preview-label"
            ).fetchSemanticsNode().config[SemanticsProperties.Text]
        )
        assertSavedDesignActions()
    }

    @Test fun saveDialogRemainsGatedThroughWorkerHeldDataStoreTransaction() {
        enterEditor()
        changeSize()
        val size = compose.onNodeWithContentDescription("Size").performScrollTo()
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        val name = "QA-" + UUID.randomUUID().toString().take(8)
        val model = compose.runOnIdle {
            ViewModelProvider(compose.activity)[StudioViewModel::class.java]
        }
        compose.onNodeWithTag("save-new-design").performScrollTo().performClick()
        compose.onNodeWithTag("design-name").performTextInput(name)
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val held = worker.submit {
            runBlocking {
                model.store.change { state ->
                    check(Looper.myLooper() != Looper.getMainLooper())
                    entered.countDown()
                    check(release.await(30, TimeUnit.SECONDS))
                    state
                }
            }
        }
        try {
            assertTrue(
                "Worker must own the DataStore transaction",
                entered.await(10, TimeUnit.SECONDS)
            )
            val save = compose.onAllNodesWithText("Save").filterToOne(hasAnyAncestor(isDialog()))
            save.assertIsEnabled().performClick()
            compose.onNodeWithText("Save your design").assertIsDisplayed()
            compose.onNodeWithTag("design-name").assertIsNotEnabled()
            save.assertIsNotEnabled()
            compose.onNodeWithText("Cancel").assertIsNotEnabled()
            assertTrue(model.state.value?.saved.orEmpty().none { it.name == name })
        } finally {
            release.countDown()
            try {
                held.get(15, TimeUnit.SECONDS)
            } finally {
                worker.shutdownNow()
            }
        }
        compose.waitUntil(10_000) {
            model.state.value?.saved.orEmpty().any { it.name == name }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Save your design").fetchSemanticsNodes().isEmpty()
        }
        val saved = model.state.value?.saved.orEmpty().single { it.name == name }
        assertEquals(size, saved.design.sizeDp, 0.1f)
        compose.onNodeWithTag("save-design").assertExists()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertDoesNotExist()
        mainList()
        runBlocking { StudioPersistence(model.store).removeDesign(saved.id) }
    }

    @Test fun editNewCursorUsesFreshDefaultsWithoutChangingHome() {
        select("Editor")
        val size = compose.onNodeWithContentDescription("Size").performScrollTo()
        size.performSemanticsAction(SemanticsActions.SetProgress) { it(48f) }
        val previous = size.fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current
        assertTrue(previous != StudioState().draft.sizeDp)

        select("Library")
        val editNew = compose.onNodeWithTag("home-library-edit-new")
        centerInViewport("studio-main-scroll", editNew)
        editNew.assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        compose.onNodeWithTag("save-new-design").assertExists()
        compose.onNodeWithTag("save-design").assertDoesNotExist()
        assertEquals(
            StudioState().draft.sizeDp,
            size.performScrollTo().fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo].current,
            0.1f
        )

        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertDoesNotExist()
        mainList().assertIsDisplayed()
        val homeSize = compose.onNode(
            hasContentDescription("Size") and hasAnyAncestor(hasTestTag("home-preview-card"))
        )
        assertEquals(
            previous,
            homeSize.performScrollTo().fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo].current,
            0.1f
        )
    }

    @Test fun explicitSuggestedLinkReopensAtTopAfterScrolling() {
        openSuggestedCollection()
        assertEquals(0f, scrollPosition("studio-detail-scroll"), 2f)
        scrollToBottom("studio-detail-scroll")
        assertTrue(scrollPosition("studio-detail-scroll") > 0f)
        compose.onNodeWithTag("studio-back").performClick()
        mainList()
        openSuggestedCollection()
        assertEquals(0f, scrollPosition("studio-detail-scroll"), 2f)
    }

    private fun openSuggestedCollection() {
        select("Library")
        val explore = hasText("Explore collections") and hasClickAction()
        compose.onNode(explore).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("All styles").assertIsDisplayed()
        compose.waitForIdle()
    }

    private fun chooseSuggestedDesign() {
        openSuggestedCollection()
        val choice = hasContentDescription("Choose Classic white") and
            hasAnyAncestor(hasTestTag("studio-detail-scroll"))
        compose.waitUntil(10_000) {
            compose.onAllNodes(choice).fetchSemanticsNodes().isNotEmpty()
        }
        val target = compose.onNode(choice)
        centerInViewport("studio-detail-scroll", target)
        target.assertIsDisplayed().assertIsEnabled().performClick()
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("save-new-design").fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError(
                "Selecting Classic white did not open Customize:\n" +
                    compose.onRoot().printToString(maxDepth = 5),
                error
            )
        }
    }

    private fun centerInViewport(scrollTag: String, target: SemanticsNodeInteraction) {
        target.performScrollTo()
        compose.waitForIdle()
        val scroll = compose.onNodeWithTag(scrollTag)
        val viewport = scroll.fetchSemanticsNode()
        val anchor = target.fetchSemanticsNode()
        val delta = (anchor.positionInRoot.y + anchor.size.height / 2f) -
            (viewport.positionInRoot.y + viewport.size.height / 2f)
        scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, delta) }
        compose.waitForIdle()
    }

    private fun savedFixtureCount(): Int = compose.runOnIdle {
        val model = ViewModelProvider(compose.activity)[StudioViewModel::class.java]
        model.state.value?.saved?.count { it.name == "Test pointer" } ?: 0
    }

    private fun waitForSavedDialog(fixtureBefore: Int) {
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("Save your design").fetchSemanticsNodes().isEmpty()
            }
        } catch (error: ComposeTimeoutException) {
            fun shown(resource: Int): Boolean = compose.onAllNodesWithText(
                compose.activity.getString(resource)
            ).fetchSemanticsNodes().isNotEmpty()
            val saving = shown(R.string.status_saving_design)
            val failed = shown(R.string.status_save_design_failed)
            val committed = savedFixtureCount() > fixtureBefore
            val updateAvailable = compose.onAllNodesWithTag("save-design")
                .fetchSemanticsNodes().isNotEmpty()
            throw AssertionError(
                "Save dialog timeout: saving=$saving; failure=$failed; " +
                    "fixtureObserved=$committed; updateAction=$updateAvailable",
                error
            )
        }
    }

    private fun saveAndUpdateDesigns() {
        enterEditor()
        changeSize()
        compose.onNodeWithTag("save-new-design").performScrollTo().performClick()
        compose.onNodeWithText("Mouse Design 1").assertExists()
        compose.onNodeWithTag("design-name").performTextInput("Test pointer")
        compose.onNodeWithText("Mouse Design 1").assertDoesNotExist()
        val fixtureBefore = savedFixtureCount()
        compose.onAllNodesWithText("Save").filterToOne(hasAnyAncestor(isDialog()))
            .assertIsEnabled().performClick()
        waitForSavedDialog(fixtureBefore)
        compose.waitForIdle()
        compose.onNodeWithTag("editor-export").assertDoesNotExist()
        compose.onNodeWithTag("editor-share").assertDoesNotExist()
        compose.onNodeWithTag("editor-remove").assertDoesNotExist()
        compose.onNodeWithTag("save-new-design").assertDoesNotExist()
        changeSize()
        compose.onNodeWithTag("save-design").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Design updated").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Save your design").assertDoesNotExist()
        compose.onNodeWithTag("editor-share-menu").performScrollTo().performClick()
        compose.onNodeWithTag("editor-share-image").assertIsEnabled()
        compose.onNodeWithTag("editor-share")
            .assertIsEnabled()
            .assertTextEquals(editorMenuLabel(R.string.editor_share_design))
        dismissTransferMenu("editor-share-menu", "editor-share-image")
        compose.onNodeWithTag("editor-export-menu").performScrollTo().performClick()
        compose.onNodeWithTag("editor-export-image").assertIsEnabled()
        compose.onNodeWithTag("editor-export").assertIsEnabled()
        dismissTransferMenu("editor-export-menu", "editor-export-image")
        compose.onNodeWithTag("editor-overflow").performScrollTo().performClick()
        compose.onNodeWithTag("editor-remove").assertIsEnabled()
        compose.onNodeWithTag("save-new-design").performClick()
        val secondName = hasText("Mouse Design 1") and hasAnyAncestor(isDialog())
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodes(secondName).fetchSemanticsNodes().size == 1
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError(
                "Save as New never opened with Mouse Design 1:\n" +
                    compose.onRoot().printToString(maxDepth = 5),
                error
            )
        }
        compose.onNode(secondName).assertExists()
        compose.onAllNodesWithText("Save").filterToOne(hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Save your design").fetchSemanticsNodes().isEmpty()
        }
    }

    private fun dismissTransferMenu(menuTag: String, itemTag: String) {
        compose.onNodeWithTag("$menuTag-popup").performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag(itemTag).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("editor-share-menu").assertExists()
    }

    private fun assertSavedDesignActions() {
        select("Library")
        compose.onNodeWithTag("import-design").performScrollTo().assertIsDisplayed()
        val actions = compose.onNodeWithContentDescription("Actions for Mouse Design 1")
        // Older Android versions clip menus opened from the edge of the viewport.
        centerInViewport("studio-main-scroll", actions)
        actions.assertIsDisplayed().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Export").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Export").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Remove").performScrollTo().assertIsDisplayed()
    }

    @Test fun unsavedEditorAndSaveNameSurviveActivityRecreation() {
        lateinit var originalModel: StudioViewModel
        compose.activityRule.scenario.onActivity { activity ->
            originalModel = ViewModelProvider(activity)[StudioViewModel::class.java]
        }
        enterEditor()
        changeSize()
        val slider = compose.onNodeWithContentDescription("Size").performScrollTo()
        val before = slider.fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo].current
        compose.waitForIdle()
        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { activity ->
            assertSame(originalModel, ViewModelProvider(activity)[StudioViewModel::class.java])
        }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("studio-detail-scroll").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            before,
            slider.performScrollTo().fetchSemanticsNode()
                .config[SemanticsProperties.ProgressBarRangeInfo].current,
            0.1f
        )
        compose.onNodeWithTag("save-new-design").performScrollTo().performClick()
        compose.onNodeWithTag("design-name").performTextInput("Unsaved candidate")
        compose.waitForIdle()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("design-name").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("design-name").assertTextContains("Unsaved candidate")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertIsDisplayed()
        compose.onNodeWithText("Leave").performClick()
        mainList().assertExists()
    }

    @Test fun suggestedDesignNamesSkipExistingNames() {
        assertEquals("Mouse Design 1", nextMouseDesignName(emptyList()) { "Mouse Design $it" })
        assertEquals(
            "Mouse Design 3",
            nextMouseDesignName(listOf("Mouse Design 1", "mouse design 2", "Other")) {
                "Mouse Design $it"
            }
        )
        assertEquals("Diseño 2", nextMouseDesignName(listOf("Diseño 1")) { "Diseño $it" })
    }

    @Test fun overviewQuickAdjustmentsAndDetailLinks() {
        mainList()
        compose.onNodeWithTag("save-design").assertDoesNotExist()
        compose.onNodeWithTag("save-new-design").assertDoesNotExist()
        select("Editor")
        val size = compose.onNodeWithContentDescription("Size").performScrollTo()
        size.performSemanticsAction(SemanticsActions.SetProgress) { it(48f) }
        compose.onNodeWithContentDescription(
            "Restore defaults: Quick adjustments"
        ).performScrollTo().performClick()
        compose.onNode(hasText("Restore defaults") and hasClickAction()).performClick()
        assertEquals(
            com.alroy.pointify.core.StudioState().draft.sizeDp,
            size.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current,
            0.1f
        )
        compose.onNodeWithText("Display scaling").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("detail-scaling").fetchSemanticsNodes().isNotEmpty() &&
                scrollPosition("studio-detail-scroll") > 0f
        }
        compose.onNodeWithTag("detail-scaling").assertIsDisplayed()
        compose.onNodeWithTag("apply-design").assertExists()
    }

    @Test fun resetOptionsRequireSeparateFactoryConfirmation() {
        mainList()
        select("Settings")
        compose.onNodeWithText("Reset").performScrollTo().performClick()
        compose.onNodeWithText("Reset options").assertIsDisplayed()
        compose.onNodeWithText("Reset settings").performClick()
        compose.onNodeWithText("Reset settings?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reset").performScrollTo().performClick()
        compose.onNodeWithText("Reset Pointify").performClick()
        compose.onNodeWithText("Reset Pointify?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reset Pointify?").assertDoesNotExist()
        compose.onNodeWithContentDescription("Expand Settings").performScrollTo().performClick()
        compose.onNodeWithText("Reset settings").performScrollTo().performClick()
        compose.onNodeWithText("Reset settings?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reset Pointify").performScrollTo().performClick()
        compose.onNodeWithText("Reset Pointify?").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Reset Pointify?").assertDoesNotExist()
    }

    @Test fun allNavigationTargetsAreOrderedAndReachable() {
        mainList()
        var previous = -1f
        listOf("Home", "Library", "Editor", "Settings").forEach { stage ->
            select(stage)
            val current = scrollPosition("studio-main-scroll")
            assertTrue(
                "Navigation target $stage must advance, got $current after $previous",
                current > previous
            )
            previous = current
        }
        assertNaturalBottom("studio-main-scroll", "studio-main-end")
        select("Home")
        assertEquals(0f, scrollPosition("studio-main-scroll"), 2f)
    }

    private fun openSettingsFromHome(): Float {
        mainList()
        select("Settings")
        // Selecting Settings scrolls to the natural end. A short viewport may hide its header.
        val expand = compose.onNode(
            hasContentDescription("Expand Settings") and
                hasAnyAncestor(hasTestTag("studio-main-scroll"))
        )
        expand.performScrollTo().assertIsDisplayed()
        val previous = scrollPosition("studio-main-scroll")
        expand.performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(
                hasTestTag("studio-detail-scroll")
            ).fetchSemanticsNodes().isNotEmpty()
        }
        return previous
    }

    @Test fun settingsExpandAndReturnWithoutConfirmation() {
        val previous = openSettingsFromHome()
        scrollToBottom("studio-detail-scroll")
        assertNaturalBottom("studio-detail-scroll", "studio-detail-end")
        compose.onNodeWithTag("studio-back").performClick()
        compose.onNodeWithText("Leave Customize?").assertDoesNotExist()
        mainList()
        assertEquals(previous, scrollPosition("studio-main-scroll"), 2f)
    }

    @Test fun navigationDoubleTapExpandsSection() {
        mainList()
        compose.onNodeWithTag("nav-Library").performTouchInput { doubleClick() }
        compose.onNodeWithTag("studio-detail-scroll").assertExists()
        compose.onNodeWithTag("studio-back").performClick()
        mainList().assertExists()
    }

    @Test fun wallpaperColorsAreAvailableOnlyOnAndroid12AndLater() {
        openSettingsFromHome()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            compose.onNodeWithText("Wallpaper colors").assertExists()
            compose.onNodeWithText(
                "Wallpaper colors require Android 12 or later."
            ).assertDoesNotExist()
        } else {
            compose.onNodeWithText("Wallpaper colors").assertDoesNotExist()
            compose.onNodeWithText("Wallpaper colors require Android 12 or later.").assertExists()
            compose.onNodeWithText("Custom colors").assertExists()
        }
    }
}

@OptIn(ExperimentalTestApi::class)
abstract class StudioCommunityNavigationChecks {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    protected fun mainList(): SemanticsNodeInteraction {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("studio-main-scroll").fetchSemanticsNodes().isNotEmpty()
        }
        return compose.onNodeWithTag("studio-main-scroll")
    }

    protected fun select(stage: String) {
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

    @Test fun communityDemoOnlyExistsInOptInAndOpensRealLocalCatalog() {
        mainList()
        val tab = compose.onNodeWithTag("nav-Community")
        if (!COMMUNITY_TABLET_ENABLED) {
            tab.assertDoesNotExist()
            return
        }
        select("Community")
        mainList().assertIsDisplayed()
        compose.onNodeWithTag("home-community-showcase").assertIsDisplayed()
        tab.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.onNodeWithTag("community-offline-demo").assertIsDisplayed()
        val title = compose.activity.getString(R.string.ui_community_arrow)
        compose.onNode(hasText(title) and hasClickAction()).performClick()
        compose.onNode(isDialog()).assertIsDisplayed()
    }

    @Test fun communityHomeCardTitleNoticeAndExpandOpenTheSamePage() {
        mainList()
        if (!COMMUNITY_TABLET_ENABLED) return
        val title = compose.activity.getString(R.string.community_host_title)
        val notice = compose.activity.getString(R.string.community_home_guest)
        val showcase = hasAnyAncestor(hasTestTag("home-community-showcase"))
        val targets = listOf(
            hasText(title) and showcase,
            hasText(notice) and showcase,
            hasContentDescription(
                compose.activity.getString(R.string.a11y_expand_section, title)
            ) and showcase
        )
        targets.forEach { target ->
            select("Community")
            compose.onNode(target, useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed().performTouchInput { click() }
            compose.onNodeWithTag("community-offline-demo").assertIsDisplayed()
            compose.onNodeWithTag("studio-main-scroll").assertDoesNotExist()
            compose.onNodeWithTag("studio-back").performClick()
            mainList().assertIsDisplayed()
        }
    }
}
