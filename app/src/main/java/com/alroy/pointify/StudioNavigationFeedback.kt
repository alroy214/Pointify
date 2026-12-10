package com.alroy.pointify

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue

private const val HOVER_SCALE = .04f
private const val PRESS_SCALE = .93f
private const val FEEDBACK_STIFFNESS = 420f

@Composable
internal fun navigationFeedback(interaction: MutableInteractionSource): Float {
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        when {
            pressed -> PRESS_SCALE
            hovered -> 1f + HOVER_SCALE
            else -> 1f
        },
        animationSpec = spring(stiffness = FEEDBACK_STIFFNESS),
        label = "Navigation interaction"
    )
    return scale
}
