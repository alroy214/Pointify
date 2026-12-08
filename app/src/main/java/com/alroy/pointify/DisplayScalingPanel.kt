package com.alroy.pointify
import android.view.Display
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.PointerRenderer
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DisplayScalingPanel(
    modifier: Modifier,
    displays: List<DisplaySpec>,
    target: DisplaySpec?,
    currentDisplayId: Int?,
    currentDisplayName: String?,
    draft: PointerDesign,
    density: Float,
    pointerDensity: Float,
    external: Boolean,
    tabletScale: Float,
    scale: Float,
    reset: () -> Unit,
    selectDisplay: (Int?) -> Unit,
    changeTabletScale: (Float) -> Unit,
    commitTabletScale: () -> Unit,
    changeExternalScale: (Float) -> Unit,
    commitExternalScale: () -> Unit,
    copyDiagnostics: () -> Unit
) {
    Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
        Panel(stringResource(R.string.ui_display_scaling), reset = reset, modifier = modifier) {
            Text(
                stringResource(R.string.ui_size_profiles),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                stringResource(
                    R.string.display_profile_explanation
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            DisplayChoices(displays, target, currentDisplayId, selectDisplay)
            DisplayScaleSliders(
                external || displays.any { it.id != Display.DEFAULT_DISPLAY },
                tabletScale,
                scale,
                changeTabletScale,
                commitTabletScale,
                changeExternalScale,
                commitExternalScale
            )
            val pixels = PointerRenderer.pixelSize(draft, pointerDensity)
            Text(
                stringResource(
                    R.string.display_next_apply,
                    pixels,
                    target?.name ?: currentDisplayName
                        ?: stringResource(R.string.display_this_screen),
                    density,
                    if (external) {
                        stringResource(
                            R.string.display_external_type
                        )
                    } else {
                        stringResource(R.string.display_tablet_type)
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                stringResource(
                    R.string.display_profile_global_note
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = copyDiagnostics) {
                Text(stringResource(R.string.ui_copy_display_diagnostics))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DisplayChoices(
    displays: List<DisplaySpec>,
    target: DisplaySpec?,
    currentDisplayId: Int?,
    selectDisplay: (Int?) -> Unit
) {
    if (displays.none { it.id != currentDisplayId } && target == null) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = target == null, onClick = {
            selectDisplay(null)
        }, label = { Text(stringResource(R.string.ui_current_screen)) })
        displays.filter {
            it.id != currentDisplayId || it.id == target?.id
        }.forEach { display ->
            FilterChip(selected = target?.id == display.id, onClick = {
                selectDisplay(display.id)
            }, label = {
                Text(
                    if (display.id ==
                        Display.DEFAULT_DISPLAY
                    ) {
                        stringResource(R.string.display_tablet)
                    } else {
                        display.name
                    }
                )
            })
        }
    }
}

@Composable
private fun DisplayScaleSliders(
    showExternal: Boolean,
    tabletScale: Float,
    scale: Float,
    changeTabletScale: (Float) -> Unit,
    commitTabletScale: () -> Unit,
    changeExternalScale: (Float) -> Unit,
    commitExternalScale: () -> Unit
) {
    val tabletFactor = stringResource(R.string.a11y_tablet_factor)
    val externalFactor = stringResource(R.string.a11y_external_factor)
    Text(
        stringResource(
            R.string.display_tablet_size,
            (tabletScale * PointerLimits.PERCENT).roundToInt()
        ),
        style = MaterialTheme.typography.titleMedium
    )
    Slider(
        value = tabletScale,
        onValueChange = changeTabletScale,
        valueRange = PointerLimits.DISPLAY_SCALE,
        steps = PointerLimits.DISPLAY_SCALE_STEPS,
        onValueChangeFinished = commitTabletScale,
        modifier = Modifier.semantics { contentDescription = tabletFactor }
    )
    if (!showExternal) return
    Text(
        stringResource(
            R.string.display_external_size,
            (scale * PointerLimits.PERCENT).roundToInt()
        ),
        style = MaterialTheme.typography.titleMedium
    )
    Slider(
        value = scale,
        onValueChange = changeExternalScale,
        valueRange = PointerLimits.DISPLAY_SCALE,
        steps = PointerLimits.DISPLAY_SCALE_STEPS,
        onValueChangeFinished = commitExternalScale,
        modifier = Modifier.semantics { contentDescription = externalFactor }
    )
}
