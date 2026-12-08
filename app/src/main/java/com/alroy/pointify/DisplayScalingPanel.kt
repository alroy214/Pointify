package com.alroy.pointify
import android.view.Display
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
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
    reset: () -> Unit,
    selectDisplay: (Int?) -> Unit,
    edit: (PointerDesign) -> Unit,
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
            DisplayScaleSliders(draft, edit)
            MiniDivider()
            Text(
                stringResource(R.string.display_apply_reference),
                style = MaterialTheme.typography.titleMedium
            )
            DisplayChoices(displays, target, currentDisplayId, selectDisplay)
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
private fun DisplayScaleSliders(draft: PointerDesign, edit: (PointerDesign) -> Unit) {
    DisplayScaleSlider(
        stringResource(
            R.string.display_tablet_size,
            (draft.defaultScale * PointerLimits.PERCENT).roundToInt()
        ),
        stringResource(R.string.a11y_tablet_factor),
        draft.defaultScale
    ) { edit(draft.copy(defaultScale = it)) }
    Text(
        stringResource(R.string.display_default_explanation),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    MiniDivider()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.display_external_title),
                style = MaterialTheme.typography.titleMedium
            )
            if (draft.externalScaleOverride == null) {
                Text(
                    stringResource(R.string.display_uses_default),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (draft.externalScaleOverride == null) {
            TextButton(onClick = { edit(draft.copy(externalScaleOverride = draft.defaultScale)) }) {
                Text(stringResource(R.string.display_customize_scale))
            }
        } else {
            TextButton(onClick = { edit(draft.copy(externalScaleOverride = null)) }) {
                Text(stringResource(R.string.display_use_default))
            }
        }
    }
    if (draft.externalScaleOverride != null) {
        DisplayScaleSlider(
            stringResource(
                R.string.display_external_size,
                (draft.externalScale * PointerLimits.PERCENT).roundToInt()
            ),
            stringResource(R.string.a11y_external_factor),
            draft.externalScale
        ) { edit(draft.copy(externalScaleOverride = it)) }
    }
}

@Composable
private fun DisplayScaleSlider(
    label: String,
    description: String,
    value: Float,
    change: (Float) -> Unit
) {
    Text(label, style = MaterialTheme.typography.titleMedium)
    Slider(
        value = value,
        onValueChange = change,
        valueRange = PointerLimits.DISPLAY_SCALE,
        steps = PointerLimits.DISPLAY_SCALE_STEPS,
        modifier = Modifier.semantics { contentDescription = description }
    )
}
