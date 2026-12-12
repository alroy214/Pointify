package com.alroy.pointify

import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.StudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorHistoryTest {
    @Test
    fun savingPreservesUndoRedoAndTracksTheNewCleanBaseline() {
        val original = PointerDesign()
        val edited = original.copy(sizeDp = 32f)
        val later = edited.copy(sizeDp = 40f)
        val editor = StudioEditorState(StudioState(draft = original))

        editor.history.record(original, edited, 1L)
        editor.draft.value = edited
        editor.markSaved(edited, "saved")
        assertFalse(editor.isDirty)
        assertTrue(editor.history.canUndo)

        editor.history.record(edited, later, 2L)
        editor.draft.value = later
        editor.undo()
        assertEquals(edited, editor.draft.value)
        assertFalse(editor.isDirty)
        assertTrue(editor.history.canRedo)

        editor.markSaved(edited, "saved-copy")
        assertTrue(editor.history.canRedo)
        editor.redo()
        assertEquals(later, editor.draft.value)
        assertTrue(editor.isDirty)
        editor.undo()
        editor.undo()
        assertEquals(original, editor.draft.value)
        assertTrue(editor.isDirty)
    }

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
