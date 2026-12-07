package com.alroy.pointify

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
    Panel("Display scaling",reset=reset,modifier=modifier) {
        Text("Size profiles",style=MaterialTheme.typography.titleMedium)
        Text("Save a different size for each display type. Choose the reference below before applying; Samsung currently accepts only one global cursor bitmap.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilterChip(selected=target==null,onClick={selectDisplay(null)},label={Text("Current screen")})
            displays.filter { it.id != currentDisplayId || it.id == target?.id }.forEach { display ->
                FilterChip(selected=target?.id==display.id,onClick={selectDisplay(display.id)},label={Text(if(display.id==Display.DEFAULT_DISPLAY) "Tablet" else display.name)})
            }
        }
        Text("Tablet size  ${(tabletScale * 100).roundToInt()}%",style=MaterialTheme.typography.titleMedium)
        Slider(value=tabletScale,onValueChange=changeTabletScale,valueRange=.25f..2f,steps=34,
            onValueChangeFinished=commitTabletScale,
            modifier=Modifier.semantics{contentDescription="Tablet pointer size factor"})
        Text("External size  ${(scale * 100).roundToInt()}%",style=MaterialTheme.typography.titleMedium)
        Slider(value=scale,onValueChange=changeExternalScale,valueRange=.25f..2f,steps=34,
            onValueChangeFinished=commitExternalScale,
            modifier=Modifier.semantics{contentDescription="External screen size factor"})
        val pixels=PointerRenderer.pixelSize(draft,pointerDensity)
        Text("Next Apply: $pixels px · ${target?.name ?: currentDisplayName ?: "this screen"} · display density ${(density * 100).roundToInt()/100f} · ${if(external) "external" else "tablet"}",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Separate profiles are stored, but Samsung applies one global cursor. Independent live scaling is unavailable with this engine.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick=copyDiagnostics) { Text("Copy display diagnostics") }


    }
    }
}
