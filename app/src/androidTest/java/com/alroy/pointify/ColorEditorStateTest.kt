package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ColorEditorStateTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun brightnessExposesAdjustableRangeAndTouchTarget() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MaterialTheme {
                ColorDialog("Test", 0xffffffff.toInt(), {}, {})
            }
        }
        val brightness = compose.onNodeWithContentDescription(
            context.getString(R.string.a11y_brightness)
        )
        brightness.assertWidthIsAtLeast(StudioDimensions.MinTouchTarget)
        brightness.performSemanticsAction(SemanticsActions.SetProgress) { action ->
            assertTrue(action(0.5f))
        }
        assertEquals(
            0.5f,
            brightness.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current,
            0.01f
        )
    }

    @Test
    fun incompleteHexCannotBeAppliedAndValidHexUpdatesRgb() {
        val state = ColorEditorState(0xff000000.toInt())
        state.editHex("12")
        assertFalse(state.valid)
        state.editHex("FF0000")
        assertTrue(state.valid)
        assertEquals(listOf("255", "0", "0"), state.channels)
        assertEquals(0xffff0000.toInt(), state.confirmedColor())
    }

    @Test
    fun invalidRgbCannotBeAppliedAndSelectionRestoresValidValues() {
        val state = ColorEditorState(0xff000000.toInt())
        state.editRgb(0, "256")
        assertFalse(state.valid)
        state.select(0xff00ff00.toInt())
        assertTrue(state.valid)
        assertEquals(listOf("0", "255", "0"), state.channels)
    }
}
