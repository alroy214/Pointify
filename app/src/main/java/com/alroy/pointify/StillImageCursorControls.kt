package com.alroy.pointify

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.alroy.pointify.core.PointerRequest

internal class StillImageCursorControls(
    private val startCursor: suspend (PointerRequest, () -> Boolean) -> Boolean,
    private val stop: (String) -> Unit
) {
    private var selectedImages by mutableStateOf(emptySet<String>())

    fun selected(id: String?): Boolean = id != null && id in selectedImages

    suspend fun start(request: PointerRequest): Boolean =
        startCursor(request) { selected(request.design.imageId) }

    fun setSelected(id: String, selected: Boolean) {
        if (selected) {
            selectedImages = selectedImages + id
        } else if (id in selectedImages) {
            selectedImages = selectedImages - id
            stop(id)
        }
    }
}

internal val LocalStillImageCursorControls =
    staticCompositionLocalOf<StillImageCursorControls?> { null }
