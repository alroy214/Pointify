package com.alroy.pointify

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.alroy.pointify.engine.STILL_IMAGE_FRAME_MS
import com.alroy.pointify.engine.stillImageScales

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
