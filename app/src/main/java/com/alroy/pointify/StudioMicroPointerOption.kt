package com.alroy.pointify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.MICRO_POINTER_SIZE_RANGE
import com.alroy.pointify.core.MicroPointer
import com.alroy.pointify.core.PointerDesign

@Composable
internal fun MicroPointerOption(design: PointerDesign, onEdit: (PointerDesign) -> Unit) {
    val label = stringResource(R.string.micro_pointer_option)
    Panel(label) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.micro_pointer_hint), Modifier.weight(1f))
            Switch(
                checked = design.microPointer,
                onCheckedChange = { onEdit(design.copy(microPointer = it)) },
                modifier = Modifier.testTag("micro-pointer-option").semantics {
                    contentDescription = label
                }
            )
        }
        if (design.microPointer) RoundedMicroPointerControls(design, onEdit)
    }
}

@Composable
private fun RoundedMicroPointerControls(design: PointerDesign, onEdit: (PointerDesign) -> Unit) {
    var showShapes by rememberSaveable { mutableStateOf(false) }
    OutlinedButton(
        onClick = { showShapes = true },
        modifier = Modifier.testTag("micro-pointer-shape")
    ) {
        Text(stringResource(R.string.micro_pointer_shape))
    }
    if (showShapes) {
        MicroPointerShapeDialog(design, close = { showShapes = false }) {
            onEdit(design.copy(microPointerRounded = it))
            showShapes = false
        }
    }
    if (design.microPointerRounded) {
        ValueSlider(
            stringResource(R.string.micro_pointer_size),
            design.microPointerSize * 100,
            MICRO_POINTER_SIZE_RANGE.start * 100..MICRO_POINTER_SIZE_RANGE.endInclusive * 100,
            SliderValueFormat.Percent
        ) { onEdit(design.copy(microPointerSize = it / 100)) }
    }
}

@Composable
private fun MicroPointerShapeDialog(
    design: PointerDesign,
    close: () -> Unit,
    choose: (Boolean) -> Unit
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.micro_pointer_shape)) },
        text = {
            Row(
                Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MicroPointerShapeTile(false, design, Modifier.weight(1f), choose)
                MicroPointerShapeTile(true, design, Modifier.weight(1f), choose)
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}

@Composable
private fun MicroPointerShapeTile(
    rounded: Boolean,
    design: PointerDesign,
    modifier: Modifier,
    choose: (Boolean) -> Unit
) {
    val selected = rounded == design.microPointerRounded
    val color = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val label = stringResource(
        if (rounded) R.string.micro_pointer_rounded else R.string.micro_pointer_arrow
    )
    Surface(
        modifier.selectable(
            selected = selected,
            role = Role.RadioButton,
            onClick = { choose(rounded) }
        ),
        color = color,
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            MicroPointerMarker(
                Modifier.size(68.dp),
                design.copy(
                    microPointerRounded = rounded,
                    microPointerX = .43f,
                    microPointerY = .43f,
                    opacity = 1f
                )
            )
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Outside the animated layer; the native Canvas origin is physical top-left in either locale. */
@Composable
internal fun MicroPointerMarker(modifier: Modifier, design: PointerDesign) {
    Canvas(modifier) {
        drawIntoCanvas {
            val edge = size.minDimension
            MicroPointer.draw(
                it.nativeCanvas,
                edge,
                design,
                MicroPointer.pixelTip(edge, design.microPointerX),
                MicroPointer.pixelTip(edge, design.microPointerY)
            )
        }
    }
}
