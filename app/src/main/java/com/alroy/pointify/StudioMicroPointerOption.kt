package com.alroy.pointify

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.LocalMicroPointerImage
import com.alroy.pointify.core.MICRO_POINTER_SIZE_RANGE
import com.alroy.pointify.core.MicroPointer
import com.alroy.pointify.core.MicroPointerStyle
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.SavedPointer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val microClickGuideColor = Color(0xffd23b57)

internal val LocalMicroPointerProfiles =
    staticCompositionLocalOf<List<SavedPointer>> { emptyList() }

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
        if (design.microPointer) MicroPointerShapeControls(design, onEdit)
    }
}

@Composable
private fun MicroPointerShapeControls(design: PointerDesign, onEdit: (PointerDesign) -> Unit) {
    var showShapes by rememberSaveable { mutableStateOf(false) }
    MicroPointerPreviewCard(design)
    OutlinedButton(
        onClick = { showShapes = true },
        modifier = Modifier.testTag("micro-pointer-shape")
    ) {
        Text(stringResource(R.string.micro_pointer_shape))
    }
    if (showShapes) {
        MicroPointerShapeDialog(design, close = { showShapes = false }) {
            onEdit(it)
            showShapes = false
        }
    }
    val style = design.microPointerStyle
    val range = MICRO_POINTER_SIZE_RANGE
    val min = MicroPointer.sizeFraction(style, range.start) * PointerLimits.PERCENT
    val max = MicroPointer.sizeFraction(style, range.endInclusive) * PointerLimits.PERCENT
    ValueSlider(
        stringResource(R.string.micro_pointer_size),
        MicroPointer.sizeFraction(design) * PointerLimits.PERCENT,
        min..max,
        SliderValueFormat.Percent
    ) {
        val size = MicroPointer.storedSize(style, it / PointerLimits.PERCENT)
        onEdit(design.copy(microPointerSize = size))
    }
}

@Composable
private fun MicroPointerPreviewCard(design: PointerDesign) {
    Card(Modifier.fillMaxWidth().testTag("micro-pointer-preview")) {
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(64.dp).padding(6.dp)) {
                MicroPointerMarker(Modifier.matchParentSize(), design)
                MicroPointerClickGuide(Modifier.matchParentSize(), design)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.micro_pointer_preview),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    stringResource(R.string.micro_pointer_click_guide),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun MicroPointerShapeDialog(
    design: PointerDesign,
    close: () -> Unit,
    choose: (PointerDesign) -> Unit
) {
    val saved = LocalMicroPointerProfiles.current
    var showSaved by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = {
            val title =
                if (showSaved) R.string.micro_pointer_inception else R.string.micro_pointer_shape
            Text(stringResource(title))
        },
        text = {
            if (showSaved) {
                SavedMicroShapes(saved) {
                    choose(design.withSavedMicroCursor(it))
                }
            } else {
                StarterMicroShapes(design) {
                    choose(
                        design.copy(
                            microPointerStyle = it,
                            microPointerSavedShape = null,
                            localMicroPointerImage = null
                        )
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) }
        },
        dismissButton = {
            if (showSaved) {
                TextButton(
                    onClick = { showSaved = false },
                    modifier = Modifier.testTag("micro-pointer-inception-back")
                ) {
                    Text(stringResource(R.string.micro_pointer_shape))
                }
            } else if (saved.isNotEmpty()) {
                TextButton(onClick = { showSaved = true }) {
                    Text(stringResource(R.string.micro_pointer_inception))
                }
            }
        }
    )
}

@Composable
private fun StarterMicroShapes(design: PointerDesign, choose: (MicroPointerStyle) -> Unit) {
    val styles = listOf(
        MicroPointerStyle.Arrow,
        MicroPointerStyle.Rounded,
        MicroPointerStyle.Dot,
        MicroPointerStyle.Diamond
    )
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        styles.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { style ->
                    MicroPointerShapeTile(style, design, Modifier.weight(1f)) { choose(style) }
                }
            }
        }
        if (design.microPointerStyle == MicroPointerStyle.Saved) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp)) {
                    val sample = design.shapeSample()
                    MicroPointerMarker(Modifier.matchParentSize(), sample)
                    MicroPointerClickGuide(Modifier.matchParentSize(), sample)
                }
                Text(stringResource(R.string.micro_pointer_from_library))
            }
        }
        Text(stringResource(R.string.micro_pointer_click_guide), Modifier.fillMaxWidth())
    }
}

@Composable
private fun SavedMicroShapes(profiles: List<SavedPointer>, choose: (SavedPointer) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.micro_pointer_library_hint),
            style = MaterialTheme.typography.bodySmall
        )
        LazyColumn(Modifier.heightIn(max = 240.dp)) {
            items(profiles, key = { it.id }) { profile ->
                OutlinedButton(onClick = { choose(profile) }, modifier = Modifier.fillMaxWidth()) {
                    MicroPointerMarker(
                        Modifier.size(48.dp),
                        PointerDesign(microPointer = true)
                            .withSavedMicroCursor(profile)
                            .shapeSample()
                    )
                    Text(profile.name, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MicroPointerShapeTile(
    style: MicroPointerStyle,
    design: PointerDesign,
    modifier: Modifier,
    choose: () -> Unit
) {
    val selected = style == design.microPointerStyle
    val color = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val label = stringResource(
        when (style) {
            MicroPointerStyle.Arrow -> R.string.micro_pointer_arrow
            MicroPointerStyle.Rounded -> R.string.micro_pointer_rounded
            MicroPointerStyle.Dot -> R.string.micro_pointer_dot
            MicroPointerStyle.Diamond -> R.string.micro_pointer_diamond
            MicroPointerStyle.Saved -> R.string.micro_pointer_from_library
        }
    )
    Surface(
        modifier.selectable(selected = selected, role = Role.RadioButton, onClick = choose),
        color = color,
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(Modifier.size(56.dp)) {
                val sample = design.copy(microPointerStyle = style).shapeSample()
                MicroPointerMarker(Modifier.matchParentSize(), sample)
                if (selected) MicroPointerClickGuide(Modifier.matchParentSize(), sample)
            }
            Text(label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

internal fun PointerDesign.withSavedMicroCursor(profile: SavedPointer): PointerDesign {
    val source = profile.design
    return copy(
        microPointerStyle = MicroPointerStyle.Saved,
        microPointerSavedShape = source.shape.takeIf { source.imageId == null },
        localMicroPointerImage = source.imageId?.let {
            LocalMicroPointerImage(it, source.hotspotX, source.hotspotY, source.opacity)
        }
    ).validated()
}

private fun PointerDesign.shapeSample(): PointerDesign = copy(
    microPointerX = .43f,
    microPointerY = .43f,
    opacity = 1f
)

/** Outside the animated layer; the native Canvas origin is physical top-left in either locale. */
@Composable
internal fun MicroPointerMarker(modifier: Modifier, design: PointerDesign) {
    val id = design.localMicroPointerImage?.id
    val context = LocalContext.current
    val images = remember(context) { LocalImages(context) }
    val loaded by produceState<Pair<String, Bitmap?>?>(null, images, id) {
        value = if (id == null) {
            null
        } else {
            id to withContext(Dispatchers.IO) { images.microPointerImage(design) }
        }
    }
    val privateImage = loaded?.takeIf { it.first == id }?.second
    Canvas(modifier) {
        drawIntoCanvas {
            val edge = size.minDimension
            MicroPointer.draw(
                it.nativeCanvas,
                edge,
                design,
                MicroPointer.pixelTip(edge, design.microPointerX),
                MicroPointer.pixelTip(edge, design.microPointerY),
                privateImage
            )
        }
    }
}

/** Editor decoration only: never part of a rendered/downloaded cursor. */
@Composable
internal fun MicroPointerClickGuide(modifier: Modifier, design: PointerDesign) {
    Canvas(modifier) {
        val edge = size.minDimension
        val point = Offset(
            MicroPointer.pixelTip(edge, design.microPointerX),
            MicroPointer.pixelTip(edge, design.microPointerY)
        )
        drawCircle(Color.White, 5.dp.toPx(), point, style = Stroke(2.dp.toPx()))
        drawCircle(microClickGuideColor, 4.dp.toPx(), point, style = Stroke(1.dp.toPx()))
    }
}
