package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.alroy.pointify.core.CursorMotionMode
import com.alroy.pointify.core.PointerDesign
import org.junit.Assert.assertEquals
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
}
