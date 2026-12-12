package com.alroy.pointify

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.roundToInt

private const val SEGMENT_CENTER = .5f
private const val HOVER_SCALE = .04f
private const val PRESS_SCALE = .93f
private const val FEEDBACK_STIFFNESS = 420f

/** Drag on the rail previews the continuous position and commits on release. */
@Composable
internal fun Modifier.railScrub(onPosition: (Float?) -> Unit, select: (Screen) -> Unit): Modifier {
    val updatePosition by rememberUpdatedState(onPosition)
    val onSelect by rememberUpdatedState(select)
    val screens = navigationScreens
    return pointerInput(screens) {
        var target = 0f
        fun update(y: Float) {
            target = (
                y / size.height.coerceAtLeast(1) * screens.size - SEGMENT_CENTER
                ).coerceIn(0f, screens.lastIndex.toFloat())
            updatePosition(target)
        }
        detectVerticalDragGestures(
            onDragStart = { update(it.y) },
            onDragEnd = {
                onSelect(screens[target.roundToInt()])
                updatePosition(null)
            },
            onDragCancel = { updatePosition(null) }
        ) { change, _ -> update(change.position.y) }
    }
}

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
