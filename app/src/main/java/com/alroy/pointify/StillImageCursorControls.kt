package com.alroy.pointify

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.alroy.pointify.core.CursorMotionMode
import com.alroy.pointify.core.DEFAULT_MICRO_POINTER_SIZE
import com.alroy.pointify.core.MicroPointerStyle
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.legacyCursorMotionMode

private typealias ModeStart = suspend (PointerRequest, CursorMotionMode, () -> Boolean) -> Boolean

internal class StillImageCursorControls(
    private val startCursor: suspend (PointerRequest, () -> Boolean) -> Boolean,
    private val stop: (Any) -> Unit,
    private val onSelected: (Any) -> Unit = {},
    private val startMode: ModeStart? = null
) {
    private var selections by mutableStateOf(emptyMap<Any, CursorMotionMode>())

    fun mode(design: PointerDesign): CursorMotionMode =
        selections[animationKey(design)] ?: CursorMotionMode.Off

    fun isOff(key: Any): Boolean = key !in selections

    fun selected(design: PointerDesign): Boolean = mode(design) != CursorMotionMode.Off

    suspend fun start(request: PointerRequest): Boolean {
        val desired = mode(request.design)
        if (desired == CursorMotionMode.Off) return false
        val stillSelected = { mode(request.design) == desired }
        val runner = startMode
        return if (runner != null) {
            runner(request, desired, stillSelected)
        } else if (desired == CursorMotionMode.AlsoAtRest) {
            startCursor(request, stillSelected)
        } else {
            false
        }
    }

    fun setSelected(image: String, selected: Boolean) =
        updateSelection(image, legacyCursorMotionMode(selected))

    fun setSelected(design: PointerDesign, selected: Boolean) =
        setMode(design, legacyCursorMotionMode(selected))

    fun setMode(design: PointerDesign, mode: CursorMotionMode) =
        updateSelection(animationKey(design), mode)

    private fun updateSelection(key: Any, mode: CursorMotionMode) {
        if ((selections[key] ?: CursorMotionMode.Off) == mode) return
        if (mode == CursorMotionMode.Off) {
            selections = selections - key
            stop(key)
        } else {
            selections = selections + (key to mode)
            onSelected(key)
        }
    }
}

internal fun animationKey(design: PointerDesign): Any = design.imageId
    ?: design.copy(
        microPointer = false,
        microPointerX = null,
        microPointerY = null,
        microPointerStyle = MicroPointerStyle.Arrow,
        microPointerSavedShape = null,
        microPointerSize = DEFAULT_MICRO_POINTER_SIZE
    ).validated()

internal val LocalStillImageCursorControls =
    staticCompositionLocalOf<StillImageCursorControls?> { null }

internal val LocalCursorAnimationAvailable = staticCompositionLocalOf { false }
