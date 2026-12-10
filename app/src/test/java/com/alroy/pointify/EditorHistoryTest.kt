package com.alroy.pointify

import com.alroy.pointify.core.PointerDesign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class EditorHistoryTest {
    @Test
    fun groupsSliderChangesAndClearsRedoOnNewEdit() {
        val history = EditorHistory()
        val original = PointerDesign()
        val middle = original.copy(sizeDp = 30f)
        val end = original.copy(sizeDp = 35f)
        history.record(original, middle, 1L)
        history.record(middle, end, 2L)
        assertEquals(original, history.undo(end))
        assertFalse(history.canUndo)
        assertEquals(end, history.redo(original))
        assertEquals(original, history.undo(end))
        history.record(original, original.copy(fill = 0xff000000.toInt()), 3L)
        assertFalse(history.canRedo)
        history.clear()
        assertFalse(history.canUndo)
    }
}
