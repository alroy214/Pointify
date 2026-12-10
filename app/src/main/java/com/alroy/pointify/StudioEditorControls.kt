package com.alroy.pointify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.Shape as PointerShape
import com.alroy.pointify.core.StudioState
import kotlin.math.roundToInt

private val HOTSPOT_MARKER = Color(0xffd23b57)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EditorControls(
    d: PointerDesign,
    onEdit: (PointerDesign) -> Unit,
    modifier: Modifier = Modifier,
    compactShapes: Boolean = false
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Panel(stringResource(R.string.ui_shape), reset = {
            onEdit(d.withShape(StudioState().draft.shape))
        }) {
            if (compactShapes) {
                CompactEditorShapePicker(d, onEdit)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PointerShape.entries.forEach { s ->
                        FilterChip(
                            selected =
                            d.imageId == null && d.shape == s,
                            onClick = {
                                onEdit(d.withShape(s))
                            },
                            modifier = Modifier.testTag("editor-shape-${s.name}"),
                            label = { Text(s.displayLabel()) }
                        )
                    }
                }
            }
        }
        if (d.imageId ==
            null
        ) {
            Panel(stringResource(R.string.ui_color_outline), reset = {
                val default = StudioState().draft
                onEdit(
                    d.copy(
                        fill = default.fill,
                        outline = default.outline,
                        strokeDp = default.strokeDp
                    )
                )
            }) {
                ColorPicker(stringResource(R.string.ui_fill), d.fill) { onEdit(d.copy(fill = it)) }
                ColorPicker(stringResource(R.string.ui_outline), d.outline) {
                    onEdit(d.copy(outline = it))
                }
                ValueSlider(
                    stringResource(R.string.ui_outline_width),
                    d.strokeDp,
                    PointerLimits.STROKE,
                    SliderValueFormat.OutlineDp
                ) {
                    onEdit(d.copy(strokeDp = it))
                }
            }
        }
        EditorSizeVisibility(d, onEdit)
    }
}

@Composable
private fun CompactEditorShapePicker(d: PointerDesign, onEdit: (PointerDesign) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = if (d.imageId ==
        null
    ) {
        d.shape.displayLabel()
    } else {
        stringResource(R.string.ui_imported_image)
    }
    Box(Modifier.fillMaxWidth()) {
        EditorSecondaryButton(
            onClick = { open = true },
            modifier = Modifier.fillMaxWidth().testTag("editor-shape-picker")
        ) {
            Text(current, Modifier.weight(1f))
            StudioVectorIcon(R.drawable.ic_action_chevron_down, StudioDimensions.ActionIcon)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            PointerShape.entries.forEach { shape ->
                DropdownMenuItem(
                    text = { Text(shape.displayLabel()) },
                    modifier = Modifier.testTag("editor-shape-${shape.name}").semantics {
                        selected = d.imageId == null && d.shape == shape
                    },
                    onClick = {
                        open = false
                        onEdit(d.withShape(shape))
                    }
                )
            }
        }
    }
}

@Composable
private fun EditorSizeVisibility(d: PointerDesign, onEdit: (PointerDesign) -> Unit) {
    Panel(stringResource(R.string.ui_size_visibility), reset = {
        onEdit(
            d.withBaseSizeDp(PointerLimits.DEFAULT_SIZE_DP).copy(
                opacity = PointerLimits.MAX_OPACITY
            )
        )
    }) {
        ValueSlider(
            stringResource(R.string.ui_size),
            d.baseSizeDp,
            d.baseSizeRange,
            SliderValueFormat.SizeDp
        ) {
            onEdit(d.withBaseSizeDp(it))
        }
        ValueSlider(
            stringResource(R.string.ui_transparency),
            (1f - d.opacity) * PointerLimits.PERCENT,
            PointerLimits.TRANSPARENCY_PERCENT,
            SliderValueFormat.Percent
        ) {
            onEdit(
                d.copy(
                    opacity =
                    1f - it / PointerLimits.PERCENT
                )
            )
        }
    }
}

internal enum class SliderValueFormat { SizeDp, OutlineDp, Percent }

@Composable
internal fun ValueSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: SliderValueFormat,
    physicalCoordinates: Boolean = false,
    change: (Float) -> Unit
) {
    val display = when (format) {
        SliderValueFormat.SizeDp -> stringResource(R.string.value_size_dp, value.roundToInt())
        SliderValueFormat.OutlineDp -> stringResource(
            R.string.value_outline_dp,
            (value * 10).roundToInt() / 10f
        )
        SliderValueFormat.Percent -> stringResource(R.string.value_percent, value.roundToInt())
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Text(display, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
    }
    // Only the physical axis is fixed LTR; labels and surrounding layout follow the locale.
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides
            if (physicalCoordinates) {
                androidx.compose.ui.unit.LayoutDirection.Ltr
            } else {
                layoutDirection
            }
    ) {
        Slider(
            value = value,
            onValueChange = change,
            valueRange = range,
            modifier = Modifier.semantics { contentDescription = label }
        )
    }
}

@Composable internal fun ColorPicker(label: String, value: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier.size(
                28.dp
            ).clip(
                CircleShape
            ).background(Color(value)).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
        )
        Spacer(Modifier.width(StudioDimensions.ContentGap))
        Text(label, Modifier.weight(1f))
        Text("#" + String.format("%06X", value and PointerLimits.RGB_MASK))
    }
    if (open) {
        ColorDialog(label, value, { open = false }, {
            onChange(it)
            open = false
        })
    }
}

@Composable internal fun Precision(
    d: PointerDesign,
    images: LocalImages,
    onEdit: (PointerDesign) -> Unit,
    modifier: Modifier = Modifier
) {
    Panel(stringResource(R.string.ui_click_point), reset = {
        onEdit(d.resetHotspot())
    }, modifier = modifier) {
        Text(
            stringResource(R.string.ui_move_the_target_to_the_exact_click_location),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            Modifier.size(
                150.dp
            ).align(
                Alignment.CenterHorizontally
            ).clip(
                RoundedCornerShape(18.dp)
            ).background(MaterialTheme.colorScheme.surfaceContainerLowest),
            contentAlignment = Alignment.Center
        ) {
            PointerPreview(d, images, Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) {
                val p = Offset(size.width * d.hotspotX, size.height * d.hotspotY)
                drawCircle(Color.White, 7.dp.toPx(), p)
                drawCircle(HOTSPOT_MARKER, 4.dp.toPx(), p)
            }
        }
        ValueSlider(
            stringResource(R.string.ui_horizontal),
            d.hotspotX * PointerLimits.PERCENT,
            PointerLimits.HOTSPOT_PERCENT,
            SliderValueFormat.Percent,
            physicalCoordinates = true
        ) {
            onEdit(
                d.copy(
                    hotspotX =
                    it / PointerLimits.PERCENT
                )
            )
        }
        ValueSlider(
            stringResource(R.string.ui_vertical),
            d.hotspotY * PointerLimits.PERCENT,
            PointerLimits.HOTSPOT_PERCENT,
            SliderValueFormat.Percent
        ) {
            onEdit(
                d.copy(
                    hotspotY =
                    it / PointerLimits.PERCENT
                )
            )
        }
    }
}
