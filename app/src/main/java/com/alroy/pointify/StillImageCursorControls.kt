package com.alroy.pointify

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.alroy.pointify.core.DEFAULT_MICRO_POINTER_SIZE
import com.alroy.pointify.core.MicroPointerStyle
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest

internal class StillImageCursorControls(
    private val startCursor: suspend (PointerRequest, () -> Boolean) -> Boolean,
    private val stop: (Any) -> Unit,
    private val onSelected: (Any) -> Unit = {}
) {
    private var selections by mutableStateOf(emptySet<Any>())

    fun selected(design: PointerDesign): Boolean = animationKey(design) in selections

    suspend fun start(request: PointerRequest): Boolean =
        startCursor(request) { selected(request.design) }

    fun setSelected(image: String, selected: Boolean) = updateSelection(image, selected)

    fun setSelected(design: PointerDesign, selected: Boolean) =
        updateSelection(animationKey(design), selected)

    private fun updateSelection(key: Any, selected: Boolean) {
        if (selected && key !in selections) {
            selections = selections + key
            onSelected(key)
        } else if (!selected && key in selections) {
            selections = selections - key
            stop(key)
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
