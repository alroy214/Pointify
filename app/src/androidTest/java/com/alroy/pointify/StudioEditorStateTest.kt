package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.core.StudioState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudioEditorStateTest {
    @Test fun selectingAndSavingDoesNotReplaceHome() {
        val original = StudioState().draft
        val other = original.copy(sizeDp = 48f)
        val editor = StudioEditorState(StudioState())
        editor.select(other, "saved")
        assertEquals(original, editor.homeDraft.value)
        assertFalse(editor.isDirty)
        val changed = other.copy(sizeDp = 32f)
        editor.draft.value = changed
        assertTrue(editor.isDirty)
        editor.markSaved(changed, "copy")
        assertFalse(editor.isDirty)
        assertEquals(original, editor.homeDraft.value)
        assertNull(editor.homeProfileId.value)
        editor.restoreFromHome()
        assertEquals(original, editor.draft.value)
        assertNull(editor.activeProfileId.value)
    }

    @Test fun successfulApplyChangesHomeAndRemovalKeepsAppearance() {
        val original = StudioState().draft
        val other = original.copy(sizeDp = 48f)
        val editor = StudioEditorState(StudioState())
        editor.select(other, "saved")
        editor.markApplied(other, "saved")
        editor.restoreFromHome()
        assertEquals(other, editor.draft.value)
        assertEquals("saved", editor.homeProfileId.value)
        editor.removeProfile("saved")
        assertNull(editor.homeProfileId.value)
        assertNull(editor.activeProfileId.value)
        assertEquals(other, editor.homeDraft.value)
        editor.reset(original)
        assertEquals(original, editor.draft.value)
        assertFalse(editor.isDirty)
    }
}
