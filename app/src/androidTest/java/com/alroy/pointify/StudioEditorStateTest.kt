package com.alroy.pointify

import androidx.compose.runtime.saveable.SaverScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.core.MicroPointerStyle
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.RetainedExpertRecipe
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
        for ((version, designFields) in listOf(3 to 9, 4 to 14, 5 to 17)) {
            val legacy = legacySnapshot(current, version, designFields)
            val restored = requireNotNull(saver.restore(legacy))
            assertEquals(editor.draft.value, restored.draft.value)
            assertTrue(restored.isDirty)
        }
    }

    private fun legacySnapshot(current: List<*>, version: Int, designFields: Int): List<Any> {
        assertEquals(6, current.first())
        assertTrue(current.size in setOf(104, 137))
        return buildList {
            add(version)
            for (offset in listOf(1, 34, 67)) {
                addAll(current.subList(offset, offset + designFields).filterNotNull())
            }
            addAll(current.subList(100, 104).filterNotNull())
            if (current.size == 137) {
                addAll(current.subList(104, 104 + designFields).filterNotNull())
            }
        }
    }

    private fun expertDesign(imageId: String, seed: Long): PointerDesign = PointerDesign(
        imageId = imageId,
        expertRecipe = RetainedExpertRecipe(
            imageId,
            "a".repeat(64),
            seed,
            listOf(3L, 5L) + List(10) { 0L },
            "b".repeat(64)
        )
    )

    @Test fun expertRecipeSurvivesRecreationInAllDesignsAndDirtyCandidate() {
        val home = expertDesign("10000000-0000-0000-0000-000000000001", 7L)
        val saved = expertDesign("20000000-0000-0000-0000-000000000002", 11L)
        val profile = SavedPointer("profile", "Expert design", saved)
        val persisted = StudioState(draft = home, saved = listOf(profile))
        val editor = StudioEditorState(persisted)
        editor.select(saved, profile.id)
        editor.edit(saved.copy(sizeDp = 48f, fill = 0xff123456.toInt()))
        val saver = StudioEditorState.saver(persisted) { true }
        val snapshot = requireNotNull(with(saver) { SaverScope { true }.save(editor) }) as List<*>
        assertEquals(6, snapshot.first())
        assertEquals(137, snapshot.size)
        val restored = requireNotNull(saver.restore(snapshot))
        assertEquals(home, restored.homeDraft.value)
        assertEquals(saved, restored.savedDraft.value)
        assertEquals(editor.draft.value, restored.draft.value)
        assertEquals(profile.id, restored.activeProfileId.value)
        assertTrue(restored.isDirty)
        assertEquals(saved.expertRecipe, restored.draft.value.expertRecipe)
        val changedRecipe = saved.copy(expertRecipe = saved.expertRecipe?.copy(seed = 12L))
        val updated = persisted.copy(saved = listOf(profile.copy(design = changedRecipe)))
        assertNull(StudioEditorState.saver(updated) { true }.restore(snapshot))
        assertNull(StudioEditorState.saver(persisted) { false }.restore(snapshot))
    }

    @Test fun recipeFreeLegacyRestoresOnlyExactKnownLocalDesigns() {
        val design = expertDesign("10000000-0000-0000-0000-000000000001", 7L)
        val profile = SavedPointer("profile", "Expert design", design)
        val persisted = StudioState(saved = listOf(profile))
        val editor = StudioEditorState(persisted)
        editor.select(design, profile.id)
        val saver = StudioEditorState.saver(persisted) { true }
        fun snapshot(): List<*> {
            val value = with(saver) { SaverScope { true }.save(editor) }
            return requireNotNull(value) as List<*>
        }
        val clean = requireNotNull(saver.restore(legacySnapshot(snapshot(), 5, 17)))
        assertEquals(design, clean.draft.value)
        assertEquals(design, clean.savedDraft.value)
        assertFalse(clean.isDirty)
        editor.edit(design.copy(sizeDp = 48f))
        val changed = requireNotNull(saver.restore(legacySnapshot(snapshot(), 5, 17)))
        assertEquals(design, changed.savedDraft.value)
        assertEquals(editor.draft.value.copy(expertRecipe = null), changed.draft.value)
        assertNull(changed.draft.value.expertRecipe)
        assertTrue(changed.isDirty)
        val updated = persisted.copy(
            saved = listOf(profile.copy(design = design.copy(sizeDp = 32f)))
        )
        assertNull(
            StudioEditorState.saver(updated) { true }.restore(legacySnapshot(snapshot(), 5, 17))
        )
    }

    @Test fun malformedOrMismatchedRecipeRejectsSnapshot() {
        val persisted = StudioState()
        val editor = StudioEditorState(persisted)
        editor.select(expertDesign("10000000-0000-0000-0000-000000000001", 7L), null)
        val saver = StudioEditorState.saver(persisted) { true }
        val snapshot = requireNotNull(with(saver) { SaverScope { true }.save(editor) }) as List<*>
        val mutations = listOf(
            51 to "20000000-0000-0000-0000-000000000002", // candidate recipe image mismatch
            51 to "", // partial empty recipe is invalid
            52 to "invalid", // digest
            54 to -1L, // seed
            55 to 2L, // token outside the retained vocabulary
            55 to 3 // wrong scalar type
        )
        for ((index, value) in mutations) {
            val corrupted = snapshot.filterNotNull().toMutableList()
            corrupted[index] = value
            assertNull(saver.restore(corrupted))
        }
        assertNull(saver.restore(snapshot.dropLast(1)))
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
