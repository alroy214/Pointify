package com.alroy.pointify

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role

/** A local preview preference. No encoding, publication, model or network transport. */
@Composable
internal fun StillImageAnimation(
    imageKey: Any,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    var enabled by remember(imageKey) { mutableStateOf(false) }
    Column(modifier) {
        content(stillImageMotion(enabled))
        Row(
            Modifier.testTag("still-image-animation").toggleable(
                value = enabled,
                role = Role.Checkbox,
                onValueChange = { enabled = it },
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
        targetValue = .86f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "preview pulse",
    )
    return Modifier.graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
