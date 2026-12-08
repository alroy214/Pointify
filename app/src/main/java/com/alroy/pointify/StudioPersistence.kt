package com.alroy.pointify

import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.core.ThemeMode
import com.alroy.pointify.core.saveProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * Persist studio edits without holding a screen, Activity or coroutine scope.
 * The caller retains responsibility for operation lifetime and UI feedback.
 */
internal class StudioPersistence(private val store: StudioStore) {
    suspend fun adjustHome(design: PointerDesign, profileId: String?) {
        store.change { current ->
            current.copy(
                draft = design,
                savedDraft = design,
                activeProfileId = profileId?.takeIf { id -> current.saved.any { it.id == id } }
            )
        }
    }

    suspend fun saveDesign(id: String, name: String?, design: PointerDesign): SavedPointer {
        var committed: SavedPointer? = null
        store.change { current ->
            current.saveProfile(id, name, design).also { next ->
                committed = next.saved.single { it.id == id }
            }
        }
        return checkNotNull(committed)
    }

    suspend fun resetDisplayProfiles() {
        store.change { it.copy(externalScale = 1f, tabletScale = 1f, densityDisplay = null) }
    }

    suspend fun resetSettings() {
        store.change {
            it.copy(
                remouseOnBoot = false,
                theme = ThemeMode.System,
                dynamic = false,
                appearance = Appearance()
            )
        }
    }

    suspend fun removeDesign(id: String) {
        store.change { current ->
            current.copy(
                saved = current.saved.filterNot { it.id == id },
                favorites = current.favorites - id,
                activeProfileId = current.activeProfileId.takeUnless { it == id }
            )
        }
    }

    suspend fun toggleFavorite(id: String) {
        store.change { current ->
            current.copy(
                favorites = if (id in
                    current.favorites
                ) {
                    current.favorites - id
                } else {
                    current.favorites + id
                }
            )
        }
    }

    suspend fun setRemouse(enabled: Boolean) {
        store.change { it.copy(remouseOnBoot = enabled) }
    }

    suspend fun selectDisplay(id: Int?) {
        store.change { it.copy(densityDisplay = id) }
    }

    suspend fun setTabletScale(scale: Float) {
        store.change { it.copy(tabletScale = scale) }
    }

    suspend fun setExternalScale(scale: Float) {
        store.change { it.copy(externalScale = scale) }
    }

    suspend fun updatePreferences(transform: (StudioState) -> StudioState) {
        store.change(transform)
    }
}

/** Acknowledge the precise committed entry only after the observable UI state contains it. */
internal suspend fun awaitDisplayedDesign(states: Flow<StudioState>, committed: SavedPointer) {
    states.first { state -> state.saved.any { it == committed } }
}
