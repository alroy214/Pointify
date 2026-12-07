package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ColorEditorStateTest {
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
