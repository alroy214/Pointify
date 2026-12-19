package com.alroy.pointify

import androidx.compose.runtime.saveable.SaverScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.core.MicroPointerStyle
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test fun savedSnapshotRestoresDirtyCandidateAndProfileIdentity() {
        val home = StudioState().draft.copy(
            microPointer = true,
            defaultScale = 1.25f,
            externalScaleOverride = 1.5f
        )
        val saved = home.copy(sizeDp = 48f, microPointerY = .19f)
        val profile = SavedPointer("profile", "Design", saved)
        val persisted = StudioState(draft = home, saved = listOf(profile))
        val editor = StudioEditorState(persisted)
        editor.select(profile.design, profile.id)
        editor.draft.value = profile.design.copy(
            sizeDp = 32f,
            microPointerStyle = MicroPointerStyle.Rounded,
            microPointerSize = .24f
        ).withClickX(.71f).withClickY(.41f)
        val saver = StudioEditorState.saver(persisted) { true }
        val snapshot = with(saver) { SaverScope { true }.save(editor) }
        assertNotNull(snapshot)
        val restored = requireNotNull(saver.restore(requireNotNull(snapshot)))
        assertTrue(restored.isDirty)
        assertEquals(editor.draft.value, restored.draft.value)
        assertEquals(profile.id, restored.activeProfileId.value)
        assertEquals(home, restored.homeDraft.value)
        assertEquals(profile.design, restored.savedDraft.value)
    }

    @Test fun oldSnapshotsRetainOrdinaryUnsavedPlacement() {
        val persisted = StudioState()
        val editor = StudioEditorState(persisted)
        editor.draft.value = persisted.draft.withClickX(.37f).withClickY(.42f)
        val saver = StudioEditorState.saver(persisted) { true }
        val current = requireNotNull(with(saver) { SaverScope { true }.save(editor) }) as List<*>
        for ((version, designFields) in listOf(3 to 9, 4 to 14)) {
            val legacy = buildList<Any> {
                add(version)
                for (offset in listOf(1, 18, 35)) {
                    addAll(current.subList(offset, offset + designFields).filterNotNull())
                }
                addAll(current.subList(52, 56).filterNotNull())
            }
            val restored = requireNotNull(saver.restore(legacy))
            assertEquals(editor.draft.value, restored.draft.value)
            assertTrue(restored.isDirty)
        }
    }

    @Test fun staleSnapshotDoesNotRestoreChangedOrRemovedProfile() {
        val profile = SavedPointer("profile", "Design", StudioState().draft.copy(sizeDp = 48f))
        val persisted = StudioState(saved = listOf(profile))
        val editor = StudioEditorState(persisted)
        editor.select(profile.design, profile.id)
        val saver = StudioEditorState.saver(persisted) { true }
        val snapshot = requireNotNull(with(saver) { SaverScope { true }.save(editor) })
        val updated = persisted.copy(
            saved = listOf(profile.copy(design = profile.design.copy(sizeDp = 32f)))
        )
        assertNull(StudioEditorState.saver(updated) { true }.restore(snapshot))
        assertNull(
            StudioEditorState.saver(persisted.copy(saved = emptyList())) {
                true
            }.restore(snapshot)
        )
    }

    @Test fun snapshotRejectsMissingImageAndChangedHome() {
        val persisted = StudioState()
        val editor = StudioEditorState(persisted)
        editor.importImage("image")
        val saver = StudioEditorState.saver(persisted) { true }
        val snapshot = requireNotNull(with(saver) { SaverScope { true }.save(editor) })
        assertNull(StudioEditorState.saver(persisted) { false }.restore(snapshot))
        val changed = persisted.copy(draft = persisted.draft.copy(sizeDp = 48f))
        assertNull(StudioEditorState.saver(changed) { true }.restore(snapshot))
    }
}
