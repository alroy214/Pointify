package com.alroy.pointify

import androidx.compose.runtime.mutableStateOf
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.StudioState

/**
 * Composition-scoped editor session. The Home selection, editing candidate
 * and library identity deliberately have independent lifetimes.
 *
 * Persistence and native side effects stay in Studio until the later
 * lifecycle-aware orchestration refactor; update only after success.
 */
internal class StudioEditorState(initial: StudioState) {
    val homeDraft = mutableStateOf(initial.draft)
    val homeProfileId = mutableStateOf(initial.activeProfileId)
    val draft = mutableStateOf(initial.draft)
    val savedDraft = mutableStateOf(initial.draft)
    val activeProfileId = mutableStateOf(initial.activeProfileId)

    val isDirty: Boolean
        get() = draft.value != savedDraft.value

    fun restoreFromHome() {
        select(homeDraft.value, homeProfileId.value)
    }

    fun select(design: PointerDesign, profileId: String?) {
        draft.value = design
        savedDraft.value = design
        activeProfileId.value = profileId
    }

    fun adjustHome(design: PointerDesign) {
        homeDraft.value = design
        savedDraft.value = design
    }

    fun markSaved(design: PointerDesign, profileId: String) {
        savedDraft.value = design
        activeProfileId.value = profileId
    }

    fun markApplied(design: PointerDesign, profileId: String?) {
        homeDraft.value = design
        homeProfileId.value = profileId
    }

    fun removeProfile(profileId: String) {
        if (activeProfileId.value == profileId) activeProfileId.value = null
        if (homeProfileId.value == profileId) homeProfileId.value = null
    }

    fun reset(defaultDesign: PointerDesign) {
        markApplied(defaultDesign, null)
        restoreFromHome()
    }
}
