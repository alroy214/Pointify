package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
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
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    StudioBottomBar(0f, Screen.Home, {}, {})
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
            kotlin.math.abs(indicator.center.x - home.center.x) < home.width / 2f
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
                    glassNavigationOrder().indexOf(active.value).toFloat(),
                    active.value,
                    { active.value = it },
                    { expanded.value = it }
                )
            }
        }
        glassNavigationOrder().forEach { screen ->
            val tab = compose.onNodeWithTag("nav-" + screen.name)
            tab.assertHeightIsAtLeast(StudioDimensions.MinTouchTarget)
            tab.assertWidthIsAtLeast(StudioDimensions.MinTouchTarget)
            val config = tab.fetchSemanticsNode().config
            assertEquals(Role.Tab, config[SemanticsProperties.Role])
            assertTrue(config.contains(SemanticsActions.OnClick))
            assertTrue(config.contains(SemanticsActions.OnLongClick))
        }
        // Compose clickables are keyboard-focusable when the host is out of touch mode.
        compose.runOnIdle {
            assertTrue(inputModeManager.requestInputMode(InputMode.Keyboard))
        }
        val home = compose.onNodeWithTag("nav-Home")
        home.performSemanticsAction(SemanticsActions.RequestFocus)
        home.assertIsFocused()
        home.performKeyInput { pressKey(Key.Tab) }
        compose.onNodeWithTag("nav-Library").assertIsFocused()
        val settings = compose.onNodeWithTag("nav-Settings")
        settings.performSemanticsAction(SemanticsActions.RequestFocus)
        settings.assertIsFocused()
        settings.performKeyInput { pressKey(Key.Enter) }
        // CombinedClickable waits for a possible second key press before committing a click.
        compose.mainClock.advanceTimeBy(doubleTapTimeout)
        compose.mainClock.advanceTimeByFrame()
        settings.assertIsSelected()
        settings.performSemanticsAction(SemanticsActions.OnLongClick)
        compose.runOnIdle {
            assertEquals(Screen.Settings, active.value)
            assertEquals(Screen.Settings, expanded.value)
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

    @Test
    fun homePreviewContainsQuickAdjustmentsAndBothActionsInLogicalOrder() {
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val design = PointerDesign()
        var apply = ""
        var customize = ""
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                MaterialTheme {
                    apply = stringResource(R.string.ui_apply_pointer)
                    customize = stringResource(R.string.ui_customize)
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        HomePointerStage(
                            images = LocalImages(LocalContext.current),
                            wide = false,
                            homeDraft = design,
                            draft = design,
                            problem = null,
                            busy = false,
                            canApply = true,
                            apply = {},
                            edit = {},
                            openDetail = { _, _ -> }
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val card = hasAnyAncestor(hasTestTag("home-preview-card"))
        val actions = hasAnyAncestor(hasTestTag("home-preview-actions"))
        val summary = compose.onNode(hasTestTag("home-preview-label") and card)
        val adjustments = compose.onNode(hasTestTag("home-preview-quick-adjustments") and card)
        val buttons = compose.onNode(hasTestTag("home-preview-actions") and card)
        val applyButton = compose.onNode(hasText(apply) and card and actions)
        val customizeButton = compose.onNode(hasText(customize) and card and actions)
        LayoutDirection.entries.forEach { layout ->
            compose.runOnIdle { direction.value = layout }
            val summaryBounds = summary.getUnclippedBoundsInRoot()
            val adjustmentBounds = adjustments.getUnclippedBoundsInRoot()
            val buttonBounds = buttons.getUnclippedBoundsInRoot()
            assertTrue(summaryBounds.bottom <= adjustmentBounds.top)
            assertTrue(adjustmentBounds.bottom <= buttonBounds.top)
            val applyX = applyButton.getUnclippedBoundsInRoot().center.x
            val customizeX = customizeButton.getUnclippedBoundsInRoot().center.x
            val correctOrder = if (layout == LayoutDirection.Ltr) {
                applyX < customizeX
            } else {
                applyX > customizeX
            }
            assertTrue(correctOrder)
        }
    }
}
