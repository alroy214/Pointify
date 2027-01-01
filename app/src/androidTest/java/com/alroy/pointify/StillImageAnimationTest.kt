package com.alroy.pointify

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.CursorMotionMode
import com.alroy.pointify.core.PointerDesign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StillImageAnimationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun enabledPreviewNotifiesNativeControllerOnlyOnSelectionChange() {
        val design = PointerDesign()
        val selected = mutableListOf<Any>()
        val stopped = mutableListOf<Any>()
        val controls = StillImageCursorControls(
            startCursor = { _, _ -> false },
            stop = { stopped.add(it) },
            onSelected = { selected.add(it) }
        )
        compose.setContent {
            MaterialTheme {
                StillImageAnimation(
                    animationKey(design),
                    checked = controls.selected(design),
                    onCheckedChange = { controls.setSelected(design, it) }
                ) { Text("Preview") }
            }
        }
        val checkbox = compose.onNodeWithTag("still-image-animation")
        checkbox.assertIsOff().performClick().assertIsOn()
        compose.runOnIdle {
            controls.setSelected(design, true)
            assertEquals(listOf(animationKey(design)), selected)
            assertEquals(emptyList<Any>(), stopped)
        }
        checkbox.performClick().assertIsOff()
        compose.runOnIdle { assertEquals(listOf(animationKey(design)), stopped) }
    }

    @Test
    fun checkboxIsOptionalAndDoesNotCarryToAnotherImage() {
        val image = mutableStateOf("first")
        compose.setContent {
            MaterialTheme {
                StillImageAnimation(image.value) { motion ->
                    Text(image.value, motion.testTag("original-still"))
                }
            }
        }
        val checkbox = compose.onNodeWithTag("still-image-animation")
        checkbox.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithTag("original-still").assertIsDisplayed()
        checkbox.performClick().assertIsOff()
        checkbox.performClick().assertIsOn()
        compose.runOnIdle { image.value = "second" }
        checkbox.assertIsOff()
        compose.onNodeWithTag("original-still").assertIsDisplayed()
    }

    @Test
    fun studioOffersAndAppliesExactlyThreeMotionSelections() {
        val design = PointerDesign()
        val controls = StillImageCursorControls(
            startCursor = { _, _ -> false },
            stop = {}
        )
        compose.setContent {
            MaterialTheme {
                StudioCursorMotionPreviews(
                    designKey = animationKey(design),
                    selected = controls.mode(design),
                    onSelected = { controls.setMode(design, it) },
                    appliesToCursor = true,
                    hotspotX = 0.5f,
                    hotspotY = 0.5f
                ) { Text("Preview") }
            }
        }
        val slider = compose.onNodeWithTag("studio-cursor-motion-slider")
        slider.assertIsDisplayed()
        compose.runOnIdle { assertEquals(CursorMotionMode.Off, controls.mode(design)) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { check(it(1f)) }
        compose.runOnIdle { assertEquals(CursorMotionMode.WhileMoving, controls.mode(design)) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { check(it(2f)) }
        compose.runOnIdle { assertEquals(CursorMotionMode.AlsoAtRest, controls.mode(design)) }
        slider.performSemanticsAction(SemanticsActions.SetProgress) { check(it(0f)) }
        compose.runOnIdle { assertEquals(CursorMotionMode.Off, controls.mode(design)) }
    }

    @Test
    fun compactHomeMotionControlShowsOnlyTitleAndCurrentState() {
        val selected = mutableStateOf(CursorMotionMode.Off)
        var title = ""
        var off = ""
        var moving = ""
        var always = ""
        var help = ""
        var hint = ""
        compose.setContent {
            MaterialTheme {
                title = stringResource(R.string.cursor_motion_control_title)
                off = stringResource(R.string.cursor_motion_slider_off)
                moving = stringResource(R.string.cursor_motion_slider_while_moving)
                always = stringResource(R.string.cursor_motion_slider_always)
                help = stringResource(R.string.still_image_animate_system_hint)
                hint = stringResource(R.string.cursor_motion_window_hint)
                StudioCursorMotionPreviews(
                    designKey = Unit,
                    selected = selected.value,
                    onSelected = { selected.value = it },
                    appliesToCursor = true,
                    hotspotX = 0.5f,
                    hotspotY = 0.5f
                ) { Text("Preview") }
            }
        }
        val slider = compose.onNodeWithTag("studio-cursor-motion-slider")
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithText(off).assertIsDisplayed()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { check(it(1f)) }
        compose.onNodeWithText(moving).assertIsDisplayed()
        compose.onNodeWithText(help).assertDoesNotExist()
        compose.onNodeWithText(hint).assertDoesNotExist()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { check(it(2f)) }
        compose.onNodeWithText(always).assertIsDisplayed()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { check(it(0f)) }
        compose.onNodeWithText(off).assertIsDisplayed()
    }

    @Test
    fun previewLabelCyclesThreeModesBelowPreviewInBothDirections() {
        val selected = mutableStateOf(CursorMotionMode.Off)
        val direction = mutableStateOf(LayoutDirection.Ltr)
        var title = ""
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                MaterialTheme {
                    title = stringResource(R.string.cursor_motion_control_title)
                    StudioCursorMotionPreviews(
                        designKey = Unit,
                        selected = selected.value,
                        onSelected = { selected.value = it },
                        appliesToCursor = false,
                        hotspotX = 0.5f,
                        hotspotY = 0.5f,
                        cycleLabel = true
                    ) { motion ->
                        Box(Modifier.fillMaxWidth().height(128.dp).then(motion).testTag("preview"))
                    }
                }
            }
        }
        val slider = compose.onNodeWithTag("studio-cursor-motion-control")
        val preview = compose.onNodeWithTag("preview")
        assertTrue(
            slider.getUnclippedBoundsInRoot().top >=
                preview.getUnclippedBoundsInRoot().bottom
        )
        val label = compose.onNodeWithText(title)
        label.performClick()
        compose.runOnIdle { assertEquals(CursorMotionMode.WhileMoving, selected.value) }
        label.performClick()
        compose.runOnIdle { assertEquals(CursorMotionMode.AlsoAtRest, selected.value) }
        label.performClick()
        compose.runOnIdle {
            assertEquals(CursorMotionMode.Off, selected.value)
            direction.value = LayoutDirection.Rtl
        }
        assertTrue(
            slider.getUnclippedBoundsInRoot().top >=
                preview.getUnclippedBoundsInRoot().bottom
        )
    }

    @Test
    fun studioMotionControlStaysCompactAtLogicalEndOfTheOriginalRow() {
        val direction = mutableStateOf(LayoutDirection.Ltr)
        var title = ""
        var help = ""
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                MaterialTheme {
                    title = stringResource(R.string.cursor_motion_control_title)
                    help = stringResource(R.string.still_image_animate_system_hint)
                    StudioCursorMotionPreviews(Unit, CursorMotionMode.Off, {}, true, 0.5f, 0.5f) {
                        Text("Preview")
                    }
                }
            }
        }
        val control = compose.onNodeWithTag("studio-cursor-motion-control")
        control.assertIsDisplayed().assertWidthIsEqualTo(80.dp).assertHeightIsEqualTo(48.dp)
        compose.onNodeWithText(help).assertDoesNotExist()
        val label = compose.onNodeWithText(title)
        val leftToRight = control.getUnclippedBoundsInRoot()
        val labelLeftToRight = label.getUnclippedBoundsInRoot()
        assertTrue(leftToRight.left >= labelLeftToRight.right)
        assertTrue(leftToRight.top < labelLeftToRight.bottom)
        compose.runOnIdle { direction.value = LayoutDirection.Rtl }
        val rightToLeft = control.getUnclippedBoundsInRoot()
        val labelRightToLeft = label.getUnclippedBoundsInRoot()
        assertTrue(rightToLeft.right <= labelRightToLeft.left)
        assertTrue(rightToLeft.top < labelRightToLeft.bottom)
    }

    @Test
    fun editorMotionLabelTapAndHeldDragSelectExactModesInBothDirections() {
        val design = PointerDesign()
        val direction = mutableStateOf(LayoutDirection.Ltr)
        val changes = mutableListOf<CursorMotionMode>()
        var off = ""
        var moving = ""
        var alwaysLabel = ""
        val scroll = ScrollState(0)
        val controls = StillImageCursorControls(startCursor = { _, _ -> false }, stop = {})
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction.value) {
                MaterialTheme {
                    off = stringResource(R.string.cursor_motion_slider_off)
                    moving = stringResource(R.string.cursor_motion_slider_while_moving)
                    alwaysLabel = stringResource(R.string.cursor_motion_slider_always)
                    Column(Modifier.height(240.dp).verticalScroll(scroll)) {
                        StudioCursorMotionPreviews(
                            designKey = animationKey(design),
                            selected = controls.mode(design),
                            onSelected = {
                                changes.add(it)
                                controls.setMode(design, it)
                            },
                            appliesToCursor = true,
                            hotspotX = 0.5f,
                            hotspotY = 0.5f
                        ) { Text("Preview") }
                        Spacer(Modifier.height(500.dp))
                    }
                }
            }
        }
        for (layout in listOf(LayoutDirection.Ltr, LayoutDirection.Rtl)) {
            compose.runOnIdle { direction.value = layout }
            val state = compose.onNodeWithTag("studio-cursor-motion-state", useUnmergedTree = true)
            state.assertIsDisplayed().assertTextEquals(off)
            state.performTouchInput { click(center) }
            state.assertTextEquals(moving)
            state.performTouchInput { click(center) }
            state.assertTextEquals(alwaysLabel)
            state.performTouchInput { click(center) }
            state.assertTextEquals(off)
            assertMotionLabelCycles(controls, design)
            assertSliderTapAndHeldDrag(layout, controls, design, changes, scroll)
        }
    }

    private fun assertSliderTapAndHeldDrag(
        layout: LayoutDirection,
        controls: StillImageCursorControls,
        design: PointerDesign,
        changes: MutableList<CursorMotionMode>,
        scroll: ScrollState
    ) {
        val always = if (layout == LayoutDirection.Ltr) .8f else .2f
        val slider = compose.onNodeWithTag("studio-cursor-motion-slider")
        // Tapping the selected physical thumb cycles once in either direction.
        slider.performTouchInput { click(Offset(width * (1f - always), center.y)) }
        compose.runOnIdle { assertEquals(CursorMotionMode.WhileMoving, controls.mode(design)) }
        slider.performTouchInput { click(Offset(width * .5f, center.y)) }
        compose.runOnIdle { assertEquals(CursorMotionMode.AlsoAtRest, controls.mode(design)) }
        slider.performTouchInput { click(Offset(width * always, center.y)) }
        compose.runOnIdle { assertEquals(CursorMotionMode.Off, controls.mode(design)) }
        // Other stops remain direct selection, with no cycling on drag release.
        slider.performTouchInput { click(Offset(width * always, center.y)) }
        compose.runOnIdle {
            assertEquals(CursorMotionMode.AlsoAtRest, controls.mode(design))
            changes.clear()
        }
        slider.performTouchInput {
            down(Offset(width * always, center.y))
            advanceEventTime(600)
            moveTo(Offset(width * .5f, center.y))
            moveTo(Offset(width * (1f - always), center.y))
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(CursorMotionMode.WhileMoving, CursorMotionMode.Off), changes)
            assertEquals(CursorMotionMode.Off, controls.mode(design))
            assertEquals(0, scroll.value)
        }
    }

    private fun assertMotionLabelCycles(controls: StillImageCursorControls, design: PointerDesign) {
        val hitTargets = listOf(
            "studio-cursor-motion-label",
            "studio-cursor-motion-icon",
            "studio-cursor-motion-title"
        )
        for (tag in hitTargets) {
            val target = compose.onNodeWithTag(tag, useUnmergedTree = true)
            target.performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(CursorMotionMode.WhileMoving, controls.mode(design)) }
            target.performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(CursorMotionMode.AlsoAtRest, controls.mode(design)) }
            target.performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(CursorMotionMode.Off, controls.mode(design)) }
        }
    }
}
