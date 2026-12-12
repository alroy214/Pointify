package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudioRtlTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun navigationOrderMirrorsInRtl() {
        val selected = mutableStateOf(Screen.Home)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    StudioBottomBar(
                        navigationScreens.indexOf(selected.value).toFloat(),
                        selected.value,
                        { selected.value = it },
                        {}
                    )
                }
            }
        }
        val home = compose.onNodeWithTag("nav-Home").fetchSemanticsNode().boundsInRoot
        val settings = compose.onNodeWithTag("nav-Settings").fetchSemanticsNode().boundsInRoot
        assertTrue("Home must appear on the right in RTL", home.center.x > settings.center.x)
        val indicator = compose.onNodeWithTag(
            "navigation-indicator"
        ).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Indicator must mirror with Home",
            kotlin.math.abs(indicator.center.x - home.center.x) < home.width / 10f
        )
        assertTrue("Indicator must have horizontal breathing room", indicator.width < home.width)
        assertTrue("Indicator must wrap icon and label", indicator.height > home.height * .75f)
        assertTrue("Indicator must leave vertical breathing room", indicator.height < home.height)
        assertTrue(
            "Indicator must be vertically centered",
            kotlin.math.abs(indicator.center.y - home.center.y) < home.height / 10f
        )
        navigationScreens.forEach { screen ->
            compose.runOnIdle { selected.value = screen }
            compose.waitForIdle()
            val tab = compose.onNodeWithTag("nav-" + screen.name).fetchSemanticsNode().boundsInRoot
            val pill = compose.onNodeWithTag(
                "navigation-indicator"
            ).fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Indicator must center on $screen",
                kotlin.math.abs(pill.center.x - tab.center.x) < tab.width / 10f
            )
        }
        scrubFromRight()
        compose.onNodeWithTag("nav-Settings").assertIsSelected()
    }

    @Test
    fun railCapsuleContainsEveryLabelAndIconWithClearance() {
        val selected = mutableStateOf(Screen.Home)
        compose.setContent {
            MaterialTheme {
                StudioRail(
                    navigationScreens.indexOf(selected.value).toFloat(),
                    selected.value,
                    { selected.value = it },
                    {}
                )
            }
        }
        val horizontalMargin = with(compose.density) { 7.dp.toPx() }
        val verticalMargin = with(compose.density) { 3.dp.toPx() }
        val trackInset = with(compose.density) { 6.dp.toPx() } - 1f
        val track = compose.onNodeWithTag("navigation-rail-track")
            .fetchSemanticsNode().boundsInRoot
        navigationScreens.forEach { screen ->
            compose.runOnIdle { selected.value = screen }
            compose.waitForIdle()
            val pill = compose.onNodeWithTag("navigation-rail-indicator")
                .fetchSemanticsNode().boundsInRoot
            assertTrue("Track left inset: $screen", pill.left - track.left >= trackInset)
            assertTrue("Track right inset: $screen", track.right - pill.right >= trackInset)
            assertTrue("Track top inset: $screen", pill.top - track.top >= trackInset)
            assertTrue("Track bottom inset: $screen", track.bottom - pill.bottom >= trackInset)
            val label = compose.onNodeWithTag("rail-label-" + screen.name, useUnmergedTree = true)
            val labelBounds = label.fetchSemanticsNode().boundsInRoot
            val icon = compose.onNodeWithTag("rail-icon-" + screen.name, useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            assertTrue(
                "Label left clearance: $screen",
                labelBounds.left - pill.left >= horizontalMargin
            )
            assertTrue(
                "Label right clearance: $screen",
                pill.right - labelBounds.right >= horizontalMargin
            )
            assertTrue(
                "Label bottom clearance: $screen",
                pill.bottom - labelBounds.bottom >= verticalMargin
            )
            assertTrue("Icon top clearance: $screen", icon.top - pill.top >= verticalMargin)
            assertUntruncatedRailLabel(screen, label, labelBounds)
        }
    }

    private fun assertUntruncatedRailLabel(
        screen: Screen,
        label: androidx.compose.ui.test.SemanticsNodeInteraction,
        labelBounds: androidx.compose.ui.geometry.Rect
    ) {
        val layouts = mutableListOf<TextLayoutResult>()
        label.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("Text layout missing: $screen", layouts.isNotEmpty())
        val layout = layouts.first()
        // Simple Text semantics reconstructs a MultiParagraph using the parent constraints.
        // Check the actual line extent, not the reconstructed paragraph container width.
        assertEquals("Single line: $screen", 1, layout.lineCount)
        assertTrue("Ellipsized label: $screen", !layout.isLineEllipsized(0))
        assertEquals(
            "Complete label: $screen",
            layout.layoutInput.text.length,
            layout.getLineEnd(0, visibleEnd = true)
        )
        val lineWidth = layout.getLineRight(0) - layout.getLineLeft(0)
        assertTrue(
            "Label $screen: line width $lineWidth, node width ${labelBounds.width}",
            lineWidth <= labelBounds.width + 1f
        )
        val lineBottom = layout.getLineBottom(0)
        assertTrue(
            "Label $screen: line bottom $lineBottom, height ${labelBounds.height}",
            lineBottom <= labelBounds.height + 1f
        )
    }

    @OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
    @Test
    fun navigationTabsExposeAccessibleRolesAndKeyboardActivation() {
        val active = mutableStateOf(Screen.Home)
        val expanded = mutableStateOf<Screen?>(null)
        lateinit var inputModeManager: InputModeManager
        var doubleTapTimeout = 0L
        compose.setContent {
            inputModeManager = LocalInputModeManager.current
            doubleTapTimeout = LocalViewConfiguration.current.doubleTapTimeoutMillis
            MaterialTheme {
                StudioBottomBar(
                    navigationScreens.indexOf(active.value).toFloat(),
                    active.value,
                    { active.value = it },
                    { expanded.value = it }
                )
            }
        }
        val communityEnabled = communityPage != null
        assertNavigationAccessibility(communityEnabled)
        // Compose clickables are keyboard-focusable when the host is out of touch mode.
        compose.runOnIdle {
            assertTrue(inputModeManager.requestInputMode(InputMode.Keyboard))
        }
        val home = compose.onNodeWithTag("nav-Home")
        home.performSemanticsAction(SemanticsActions.RequestFocus)
        home.assertIsFocused()
        home.performKeyInput { pressKey(Key.Tab) }
        compose.onNodeWithTag("nav-Library").assertIsFocused()
        if (communityEnabled) {
            val community = compose.onNodeWithTag("nav-Community")
            community.performSemanticsAction(SemanticsActions.RequestFocus)
            community.assertIsFocused()
            community.performKeyInput { pressKey(Key.Enter) }
            compose.mainClock.advanceTimeBy(doubleTapTimeout)
            compose.mainClock.advanceTimeByFrame()
            community.assertIsSelected()
        }
        val settings = compose.onNodeWithTag("nav-Settings")
        settings.performSemanticsAction(SemanticsActions.RequestFocus)
        settings.assertIsFocused()
        settings.performKeyInput { pressKey(Key.Enter) }
        // CombinedClickable waits for a possible second key press before committing a click.
        compose.mainClock.advanceTimeBy(doubleTapTimeout)
        compose.mainClock.advanceTimeByFrame()
        settings.assertIsSelected()
        compose.waitForIdle()
        val tab = settings.fetchSemanticsNode().boundsInRoot
        val pill = compose.onNodeWithTag("navigation-indicator").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Indicator must center on the final LTR tab",
            kotlin.math.abs(pill.center.x - tab.center.x) < tab.width / 10f
        )
        settings.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.runOnIdle {
            assertEquals(Screen.Settings, active.value)
            assertEquals(Screen.Settings, expanded.value)
        }
        scrubFromRight()
        home.assertIsSelected()
    }

    private fun scrubFromRight() {
        compose.onNodeWithTag("navigation-track").performTouchInput {
            val inset = width / (2f * navigationScreens.size)
            swipe(Offset(width - inset, center.y), Offset(inset, center.y))
        }
        compose.waitForIdle()
    }

    private fun assertNavigationAccessibility(communityEnabled: Boolean) {
        val expected = if (communityEnabled) {
            listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Community, Screen.Settings)
        } else {
            listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Settings)
        }
        assertEquals(expected, navigationScreens)
        if (!communityEnabled) compose.onNodeWithTag("nav-Community").assertDoesNotExist()
        expected.forEach { screen ->
            val tab = compose.onNodeWithTag("nav-" + screen.name)
            tab.assertHeightIsAtLeast(StudioDimensions.MinTouchTarget)
            tab.assertWidthIsAtLeast(StudioDimensions.MinTouchTarget)
            val config = tab.fetchSemanticsNode().config
            assertEquals(Role.Tab, config[SemanticsProperties.Role])
            assertTrue(config.contains(SemanticsActions.OnClick))
            assertTrue(config.contains(SemanticsActions.OnLongClick))
        }
    }

    @Test
    fun physicalHorizontalSliderKeepsLeftToRightCoordinatesInRtl() {
        val physical = mutableFloatStateOf(50f)
        val logical = mutableFloatStateOf(50f)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    Column {
                        ValueSlider(
                            "Physical axis",
                            physical.floatValue,
                            0f..100f,
                            SliderValueFormat.Percent,
                            physicalCoordinates = true
                        ) {
                            physical.floatValue =
                                it
                        }
                        ValueSlider(
                            "Logical axis",
                            logical.floatValue,
                            0f..100f,
                            SliderValueFormat.Percent
                        ) { logical.floatValue = it }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Physical axis").performTouchInput {
            click(Offset(width * 0.2f, height / 2f))
        }
        compose.onNodeWithContentDescription("Logical axis").performTouchInput {
            click(Offset(width * 0.2f, height / 2f))
        }
        compose.runOnIdle {
            assertTrue("Physical X must increase from left to right", physical.floatValue < 35f)
            assertTrue(
                "Ordinary RTL sliders must increase from right to left",
                logical.floatValue > 65f
            )
        }
    }
}
