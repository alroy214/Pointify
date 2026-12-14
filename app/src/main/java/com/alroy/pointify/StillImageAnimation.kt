package com.alroy.pointify

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.engine.STILL_IMAGE_FRAME_MS
import com.alroy.pointify.engine.stillImageScales

internal class StillImageCursorControls(
    private val startCursor: suspend (PointerRequest, () -> Boolean) -> Boolean,
    private val stop: (String) -> Unit,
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

/** A local preview preference. No encoding, publication, model or network transport. */
@Composable
internal fun StillImageAnimation(
    imageKey: Any,
    modifier: Modifier = Modifier,
    checked: Boolean? = null,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    var localEnabled by remember(imageKey) { mutableStateOf(false) }
    val enabled = checked ?: localEnabled
    val toggle = onCheckedChange ?: { value: Boolean -> localEnabled = value }
    Column(modifier) {
        content(stillImageMotion(enabled))
        Row(
            Modifier.testTag("still-image-animation").toggleable(
                value = enabled,
                role = Role.Checkbox,
                onValueChange = toggle,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = enabled, onCheckedChange = null)
            Text(stringResource(R.string.still_image_animate_locally))
        }
    }
}

@Composable
private fun stillImageMotion(enabled: Boolean): Modifier {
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
        label = "preview pulse",
    )
    return Modifier.graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
