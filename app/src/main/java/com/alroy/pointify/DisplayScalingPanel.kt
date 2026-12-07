package com.alroy.pointify

import com.alroy.pointify.core.PointerLimits

import androidx.compose.ui.res.stringResource

import android.view.Display
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.PointerDesign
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
    Panel(stringResource(R.string.ui_display_scaling),reset=reset,modifier=modifier) {
        Text(stringResource(R.string.ui_size_profiles),style=MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.ui_save_a_different_size_for_each_display_type_choose_the_reference_below_befo),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(selected=target==null,onClick={selectDisplay(null)},label={Text(stringResource(R.string.ui_current_screen))})
            displays.filter { it.id != currentDisplayId || it.id == target?.id }.forEach { display ->
                FilterChip(selected=target?.id==display.id,onClick={selectDisplay(display.id)},label={Text(if(display.id==Display.DEFAULT_DISPLAY) "Tablet" else display.name)})
            }
        }
        Text("Tablet size  ${(tabletScale * 100).roundToInt()}%",style=MaterialTheme.typography.titleMedium)
        Slider(value=tabletScale,onValueChange=changeTabletScale,valueRange=PointerLimits.DISPLAY_SCALE,steps=PointerLimits.DISPLAY_SCALE_STEPS,
            onValueChangeFinished=commitTabletScale,
            modifier=Modifier.semantics{contentDescription="Tablet pointer size factor"})
        Text("External size  ${(scale * 100).roundToInt()}%",style=MaterialTheme.typography.titleMedium)
        Slider(value=scale,onValueChange=changeExternalScale,valueRange=PointerLimits.DISPLAY_SCALE,steps=PointerLimits.DISPLAY_SCALE_STEPS,
            onValueChangeFinished=commitExternalScale,
            modifier=Modifier.semantics{contentDescription="External screen size factor"})
        val pixels=PointerRenderer.pixelSize(draft,pointerDensity)
        Text("Next Apply: $pixels px · ${target?.name ?: currentDisplayName ?: "this screen"} · display density ${(density * 100).roundToInt()/100f} · ${if(external) "external" else "tablet"}",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.ui_separate_profiles_are_stored_but_samsung_applies_one_global_cursor_independ),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick=copyDiagnostics) { Text(stringResource(R.string.ui_copy_display_diagnostics)) }


    }
    }
}
