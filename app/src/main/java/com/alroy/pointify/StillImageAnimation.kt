package com.alroy.pointify

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.CursorMotionMode
import com.alroy.pointify.engine.STILL_IMAGE_FRAME_MS
import com.alroy.pointify.engine.StudioMouseMotion
import com.alroy.pointify.engine.stillImageScales
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** The preview reacts immediately. An editor can also retain this choice for Apply. */
@Composable
internal fun StillImageAnimation(
    imageKey: Any,
    modifier: Modifier = Modifier,
    checked: Boolean? = null,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    appliesToCursor: Boolean = false,
    hotspotX: Float = .5f,
    hotspotY: Float = .5f,
    content: @Composable (Modifier) -> Unit
) {
    var localEnabled by remember(imageKey) { mutableStateOf(false) }
    val enabled = checked ?: localEnabled
    val toggle = onCheckedChange ?: { value: Boolean -> localEnabled = value }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        content(stillImageMotion(enabled, hotspotX, hotspotY))
        StillImageMotionControl(enabled, appliesToCursor, toggle)
    }
}

@Composable
private fun StillImageMotionControl(
    enabled: Boolean,
    appliesToCursor: Boolean,
    toggle: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (enabled) colors.primaryContainer else colors.surfaceContainerHigh,
        label = "motion control"
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = background,
        contentColor = if (enabled) colors.onPrimaryContainer else colors.onSurface
    ) {
        Row(
            Modifier.testTag("still-image-animation")
                .toggleable(value = enabled, role = Role.Switch, onValueChange = toggle)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_action_motion), contentDescription = null)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.still_image_animate_locally),
                    style = MaterialTheme.typography.labelLarge
                )
                val help = if (appliesToCursor) {
                    R.string.still_image_animate_system_hint
                } else {
                    R.string.still_image_animate_preview_hint
                }
                Text(stringResource(help), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = enabled, onCheckedChange = null)
        }
    }
}

@Composable
private fun stillImageMotion(enabled: Boolean, hotspotX: Float, hotspotY: Float): Modifier {
    if (!enabled) return Modifier
    val transition = rememberInfiniteTransition(label = "still image preview")
    val scale = transition.animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            keyframes {
                durationMillis = stillImageScales.size * STILL_IMAGE_FRAME_MS
                stillImageScales.forEachIndexed { index, value ->
                    value at (index * STILL_IMAGE_FRAME_MS)
                }
                1f at durationMillis
            }
        ),
        label = "preview pulse"
    )
    return Modifier.graphicsLayer {
        transformOrigin = TransformOrigin(hotspotX, hotspotY)
        scaleX = scale.value
        scaleY = scale.value
    }
}

/** Native moving-only motion follows mouse input delivered to this Pointify window. */
@Composable
internal fun StudioCursorMotionPreviews(
    designKey: Any,
    selected: CursorMotionMode?,
    onSelected: ((CursorMotionMode) -> Unit)?,
    appliesToCursor: Boolean,
    hotspotX: Float,
    hotspotY: Float,
    compactCard: Boolean = false,
    cycleLabel: Boolean = true,
    content: @Composable (Modifier) -> Unit
) {
    var localMode by remember(designKey) { mutableStateOf(CursorMotionMode.Off) }
    val mode = selected ?: localMode
    val change = onSelected ?: { value: CursorMotionMode -> localMode = value }
    val previewMotion = when (mode) {
        CursorMotionMode.Off -> false
        CursorMotionMode.AlsoAtRest -> true
        CursorMotionMode.WhileMoving -> movingPreview()
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        content(stillImageMotion(previewMotion, hotspotX, hotspotY))
        val colors = MaterialTheme.colorScheme
        val enabled = mode != CursorMotionMode.Off
        val background by animateColorAsState(
            if (enabled) colors.primaryContainer else colors.surfaceContainerHigh,
            label = "motion control"
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = background,
            contentColor = if (enabled) colors.onPrimaryContainer else colors.onSurface
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_action_motion), contentDescription = null)
                }
                val labelAction = if (cycleLabel) {
                    Modifier.clickable(role = Role.Button) {
                        val modes = CursorMotionMode.entries
                        change(modes[(mode.ordinal + 1) % modes.size])
                    }
                } else {
                    Modifier
                }
                CursorMotionLabels(
                    mode,
                    appliesToCursor,
                    compactCard,
                    Modifier.weight(1f),
                    labelAction
                )
                CursorMotionModeSlider(mode, change, compactCard)
            }
        }
    }
}

@Composable
private fun CursorMotionLabels(
    mode: CursorMotionMode,
    appliesToCursor: Boolean,
    compactCard: Boolean,
    modifier: Modifier,
    labelAction: Modifier
) {
    Column(modifier) {
        Text(
            stringResource(cursorMotionTitle(compactCard)),
            modifier = Modifier.testTag("studio-cursor-motion-label").then(labelAction),
            style = MaterialTheme.typography.labelLarge
        )
        if (compactCard) {
            Text(
                stringResource(cursorMotionModeLabel(mode)),
                style = MaterialTheme.typography.bodySmall
            )
        } else {
            if (mode == CursorMotionMode.WhileMoving) {
                Text(
                    stringResource(R.string.cursor_motion_window_hint),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            val help = if (appliesToCursor) {
                R.string.still_image_animate_system_hint
            } else {
                R.string.still_image_animate_preview_hint
            }
            Text(stringResource(help), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CursorMotionModeSlider(
    mode: CursorMotionMode,
    change: (CursorMotionMode) -> Unit,
    compactCard: Boolean
) {
    val options = CursorMotionMode.entries
    val currentLabel = stringResource(cursorMotionModeLabel(mode))
    val controlLabel = stringResource(cursorMotionTitle(compactCard))
    val direction = LocalLayoutDirection.current
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.size(width = 80.dp, height = 48.dp).clipToBounds()
            .testTag("studio-cursor-motion-control"),
        contentAlignment = Alignment.Center
    ) {
        CursorMotionPill(mode, focused)
        Box(
            Modifier.fillMaxSize()
                .testTag("studio-cursor-motion-slider")
                .semantics {
                    contentDescription = controlLabel
                    stateDescription = currentLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        mode.ordinal.toFloat(), 0f..options.lastIndex.toFloat(), options.size - 2
                    )
                    setProgress { raw ->
                        val next = options[raw.roundToInt().coerceIn(options.indices)]
                        if (next == mode) {
                            false
                        } else {
                            change(next)
                            true
                        }
                    }
                }
                .onFocusChanged { focused = it.isFocused }
                .onMotionSelectorKey(mode, change, direction)
                .focusable()
                .motionSelectorTouch(mode, change, direction)
        )
    }
}

private fun Modifier.onMotionSelectorKey(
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
private fun Modifier.motionSelectorTouch(
    mode: CursorMotionMode,
    change: (CursorMotionMode) -> Unit,
    direction: LayoutDirection
): Modifier {
    val currentMode by rememberUpdatedState(mode)
    val currentChange by rememberUpdatedState(change)
    return pointerInput(direction) {
        detectTapGestures { position ->
            val next = cursorMotionAt(position.x, size.width, direction)
            if (next != currentMode) currentChange(next)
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

/** Flat tonal track; the visible thumb follows the original three discrete slider positions. */
@Composable
private fun CursorMotionPill(mode: CursorMotionMode, focused: Boolean) {
    val options = CursorMotionMode.entries
    val colors = MaterialTheme.colorScheme
    val position by animateFloatAsState(
        mode.ordinal.toFloat(),
        animationSpec = tween(durationMillis = 160),
        label = "motion selector position"
    )
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = colors.surfaceContainerHighest,
        border = BorderStroke(1.dp, if (focused) colors.primary else colors.outlineVariant)
    ) {
        Canvas(Modifier.size(width = 72.dp, height = 28.dp)) {
            fun physicalIndex(logical: Float): Float =
                if (layoutDirection == LayoutDirection.Rtl) options.lastIndex - logical else logical
            val thumbCenter = 12.dp.toPx() + physicalIndex(position) * 24.dp.toPx()
            val radius = 11.dp.toPx()
            val thumbOrigin = Offset(thumbCenter - radius, center.y - radius)
            val thumbSize = Size(radius * 2, radius * 2)
            val thumbCorner = CornerRadius(radius)
            drawRoundRect(colors.surface, thumbOrigin, thumbSize, thumbCorner)
            options.forEach { option ->
                val x = 12.dp.toPx() + physicalIndex(option.ordinal.toFloat()) * 24.dp.toPx()
                val selected = option == mode
                drawCircle(
                    color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    radius = if (selected) 4.5.dp.toPx() else 3.dp.toPx(),
                    center = Offset(x, center.y)
                )
            }
        }
    }
}

private fun cursorMotionTitle(compactCard: Boolean): Int =
    if (compactCard) R.string.cursor_motion_control_title else R.string.still_image_animate_locally

private fun cursorMotionModeLabel(mode: CursorMotionMode): Int = when (mode) {
    CursorMotionMode.Off -> R.string.cursor_motion_slider_off
    CursorMotionMode.WhileMoving -> R.string.cursor_motion_slider_while_moving
    CursorMotionMode.AlsoAtRest -> R.string.cursor_motion_slider_always
}

@Composable
private fun movingPreview(): Boolean {
    val deadline by StudioMouseMotion.activeUntil.collectAsState()
    var moving by remember { mutableStateOf(false) }
    LaunchedEffect(deadline) {
        val remaining = deadline - SystemClock.elapsedRealtime()
        moving = remaining > 0
        if (remaining > 0) {
            delay(remaining)
            moving = StudioMouseMotion.moving(SystemClock.elapsedRealtime())
        }
    }
    return moving
}
