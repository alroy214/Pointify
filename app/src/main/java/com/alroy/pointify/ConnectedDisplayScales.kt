package com.alroy.pointify

import android.view.Display
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.StudioState
import com.alroy.pointify.engine.AdaptiveScalingService
import com.alroy.pointify.engine.ConnectedDisplay

@Composable
internal fun ConnectedDisplayScales(
    state: StudioState,
    update: ((StudioState) -> StudioState) -> Unit
) {
    val context = LocalContext.current
    val displays by produceState(emptyMap<Int, ConnectedDisplay>(), context) {
        AdaptiveScalingService.displayChanges(context).collect { value = it }
    }
    if (displays.size < 2) return
    val design = state.lastPointerRequest?.design ?: state.draft
    val range = PointerLimits.DISPLAY_SCALE
    val minimum = range.start * PointerLimits.PERCENT
    val maximum = range.endInclusive * PointerLimits.PERCENT
    val percentRange = minimum..maximum
    Panel(stringResource(R.string.connected_display_scales)) {
        displays.values.forEach { display ->
            val key = display.fingerprint
            val fallback = if (display.id == Display.DEFAULT_DISPLAY) {
                design.defaultScale
            } else {
                design.externalScale
            }
            if (key == null) {
                Text(stringResource(R.string.display_identity_ambiguous, display.name))
            } else {
                val scale = state.displayScaleOverrides[key] ?: fallback
                ValueSlider(
                    display.name,
                    scale * PointerLimits.PERCENT,
                    percentRange,
                    SliderValueFormat.Percent
                ) { value ->
                    update {
                        it.copy(
                            displayScaleOverrides = it.displayScaleOverrides +
                                (key to value / PointerLimits.PERCENT)
                        )
                    }
                }
                if (key in state.displayScaleOverrides) {
                    TextButton(onClick = {
                        update {
                            it.copy(displayScaleOverrides = it.displayScaleOverrides - key)
                        }
                    }) {
                        Text(stringResource(R.string.display_use_default))
                    }
                }
            }
        }
        Text(stringResource(R.string.display_identity_note))
    }
}
