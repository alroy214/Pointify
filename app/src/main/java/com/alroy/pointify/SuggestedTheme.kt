package com.alroy.pointify

import com.alroy.foundation.appearance.SuggestedTheme as SharedTheme
import com.alroy.foundation.appearance.appearanceForMode as sharedAppearanceForMode
import com.alroy.foundation.appearance.suggestedThemes as sharedSuggestedThemes
import com.alroy.pointify.core.Appearance
import com.alroy.pointify.core.StudioState

internal class SuggestedTheme(private val shared: SharedTheme) {
    val name = shared.name
    val mode = shared.mode.toPointifyTheme()
    val accent = shared.accent
    val surface = shared.surface

    fun matches(state: StudioState): Boolean = shared.matches(state.toSharedSettings())

    fun applyTo(state: StudioState): StudioState {
        val next = shared.applyTo(state.toSharedSettings())
        return state.copy(
            dynamic = next.dynamic,
            appearance = state.appearance.withSharedColors(next.appearance)
        )
    }
}

internal val suggestedThemes = sharedSuggestedThemes.map(::SuggestedTheme)

internal fun appearanceForMode(appearance: Appearance, dark: Boolean): Appearance =
    appearance.withSharedColors(sharedAppearanceForMode(appearance.toSharedColors(), dark))
