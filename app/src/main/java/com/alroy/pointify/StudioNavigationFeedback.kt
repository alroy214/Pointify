package com.alroy.pointify

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue

// Only the selected capsule travels. Press/hover/focus use a local, static tint.
internal fun navigationFeedbackAlpha(pressed: Boolean, hovered: Boolean, focused: Boolean): Float =
    when {
        pressed -> .10f
        focused -> .08f
        hovered -> .04f
        else -> 0f
    }

@Composable
internal fun navigationFeedback(interaction: MutableInteractionSource): Float {
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    return navigationFeedbackAlpha(pressed, hovered, focused)
}
