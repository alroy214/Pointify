package com.alroy.pointify

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.LayoutDirection
import com.alroy.pointify.core.CursorMotionMode
import kotlin.math.roundToInt

internal fun Modifier.onMotionSelectorKey(
    mode: CursorMotionMode,
    change: (CursorMotionMode) -> Unit,
    direction: LayoutDirection
): Modifier = onKeyEvent { event ->
    val physicalStep = when (event.key) {
        Key.DirectionLeft -> -1
        Key.DirectionRight -> 1
        else -> 0
    }
    if (event.type != KeyEventType.KeyDown || physicalStep == 0) {
        false
    } else {
        val options = CursorMotionMode.entries
        val logicalStep = if (direction == LayoutDirection.Rtl) -physicalStep else physicalStep
        val next = options[(mode.ordinal + logicalStep).coerceIn(options.indices)]
        if (next != mode) change(next)
        true
    }
}

/** Match touch stops to the three actual drawn centers (16, 40, 64 of the 80 dp hit area). */
private fun cursorMotionAt(x: Float, width: Int, direction: LayoutDirection): CursorMotionMode {
    val options = CursorMotionMode.entries
    val physical = ((x / width.coerceAtLeast(1) - .2f) / .3f)
        .roundToInt().coerceIn(options.indices)
    val logical = if (direction == LayoutDirection.Rtl) options.lastIndex - physical else physical
    return options[logical]
}

@Composable
internal fun Modifier.motionSelectorTouch(
    mode: CursorMotionMode,
    change: (CursorMotionMode) -> Unit,
    direction: LayoutDirection
): Modifier {
    val currentMode by rememberUpdatedState(mode)
    val currentChange by rememberUpdatedState(change)
    return pointerInput(direction) {
        detectTapGestures { position ->
            val tapped = cursorMotionAt(position.x, size.width, direction)
            val options = CursorMotionMode.entries
            val next = if (tapped == currentMode) {
                options[(currentMode.ordinal + 1) % options.size]
            } else {
                tapped
            }
            currentChange(next)
        }
    }.pointerInput(direction) {
        var last = currentMode
        fun select(x: Float) {
            val next = cursorMotionAt(x, size.width, direction)
            if (next != last) {
                last = next
                currentChange(next)
            }
        }
        detectHorizontalDragGestures(
            onDragStart = { position ->
                last = currentMode
                select(position.x)
            },
            onHorizontalDrag = { pointer, _ -> select(pointer.position.x) }
        )
    }
}
