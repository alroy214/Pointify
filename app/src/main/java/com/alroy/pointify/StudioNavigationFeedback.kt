package com.alroy.pointify

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue

private const val NAVIGATION_PRESS_TINT = .10f
private const val NAVIGATION_FOCUS_TINT = .08f
private const val NAVIGATION_HOVER_TINT = .04f

// Only the selected capsule travels. Press/hover/focus use a local, static tint.
internal fun navigationFeedbackAlpha(pressed: Boolean, hovered: Boolean, focused: Boolean): Float =
    when {
        pressed -> NAVIGATION_PRESS_TINT
        focused -> NAVIGATION_FOCUS_TINT
        hovered -> NAVIGATION_HOVER_TINT
        else -> 0f
    }

@Composable
internal fun navigationFeedback(interaction: MutableInteractionSource): Float {
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    return navigationFeedbackAlpha(pressed, hovered, focused)
}
