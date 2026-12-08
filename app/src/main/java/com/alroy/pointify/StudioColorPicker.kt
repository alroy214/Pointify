package com.alroy.pointify

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alroy.pointify.core.PointerLimits
import java.util.Locale

private const val HUE_SEGMENTS = 6
private const val HUE_SEGMENT_DEGREES = 60f
private const val FULL_HUE = 360f
private const val MAX_HUE = 359.99f
private const val RGB_MAX = 255
private const val HEX_LENGTH = 6
private val hexPattern = Regex("[0-9a-fA-F]*")
private val rgbPattern = Regex("[0-9]{0,3}")
private val presetColors = listOf(
    0xffffffff, 0xffcbd5e1, 0xff64748b, 0xff0f172a, 0xfff43f5e,
    0xfffb7185, 0xfff97316, 0xfffbbf24, 0xffa3e635, 0xff22c55e,
    0xff14b8a6, 0xff06b6d4, 0xff38bdf8, 0xff3b82f6, 0xff6366f1,
    0xff8b5cf6, 0xffa855f7, 0xffd946ef, 0xffec4899, 0xfff5d0fe
).map {
    it.toInt()
}

private fun colorHex(color: Int): String =
    String.format(Locale.ROOT, "%06X", color and PointerLimits.RGB_MASK)

internal class ColorEditorState(value: Int) {
    private val initial = FloatArray(3).also { android.graphics.Color.colorToHSV(value, it) }
    var hue by mutableFloatStateOf(initial[0])
        private set
    var saturation by mutableFloatStateOf(initial[1])
        private set
    var brightness by mutableFloatStateOf(initial[2])
        private set
    var hex by mutableStateOf(colorHex(value))
        private set
    var red by mutableStateOf(android.graphics.Color.red(value).toString())
        private set
    var green by mutableStateOf(android.graphics.Color.green(value).toString())
        private set
    var blue by mutableStateOf(android.graphics.Color.blue(value).toString())
        private set

    val channels: List<String> get() = listOf(red, green, blue)
    val chosen: Color get() = Color.hsv(hue, saturation, brightness)
    val validHex: Boolean get() = hex.length == HEX_LENGTH && hex.matches(hexPattern)
    val valid: Boolean get() = validHex && channels.all { channelValid(it) }
    val rgb: Int get() = chosen.toArgb()

    fun select(color: Int) {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color, hsv)
        update(if (hsv[1] == 0f) hue else hsv[0], hsv[1], hsv[2])
    }

    fun selectPoint(x: Float, y: Float) =
        update(x.coerceIn(0f, 1f) * MAX_HUE, 1f - y.coerceIn(0f, 1f), brightness)

    fun selectBrightness(y: Float) = update(hue, saturation, 1f - y.coerceIn(0f, 1f))

    fun editHex(input: String) {
        val next = input.removePrefix("#").take(HEX_LENGTH)
        if (!next.matches(hexPattern)) return
        hex = next
        if (validHex) select(confirmedColor())
    }

    fun confirmedColor(): Int =
        (PointerLimits.OPAQUE_ARGB or hex.toLong(PointerLimits.HEX_RADIX)).toInt()

    fun editRgb(index: Int, input: String) {
        if (!input.matches(rgbPattern)) return
        when (index) {
            0 -> red = input
            1 -> green = input
            else -> blue = input
        }
        if (channels.all { channelValid(it) }) {
            select(android.graphics.Color.rgb(red.toInt(), green.toInt(), blue.toInt()))
        }
    }

    private fun update(h: Float, s: Float, v: Float) {
        hue = h
        saturation = s
        brightness = v
        val color = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))
        hex = colorHex(color)
        red = android.graphics.Color.red(color).toString()
        green = android.graphics.Color.green(color).toString()
        blue = android.graphics.Color.blue(color).toString()
    }

    companion object {
        fun channelValid(value: String): Boolean = (value.toIntOrNull() ?: -1) in 0..RGB_MAX
    }
}

@Composable
internal fun ColorDialog(
    label: String,
    value: Int,
    dismiss: () -> Unit,
    choose: (Int) -> Unit,
    reset: (() -> Unit)? = null
) {
    val editor = remember(value) { ColorEditorState(value) }
    var confirmDefault by remember { mutableStateOf(false) }
    val title = stringResource(R.string.dialog_color_title, label)
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
            ) {
                ColorSpectrum(editor, value)
                ColorFields(editor)
                ColorSwatches(editor)
                if (reset != null) {
                    TextButton(onClick = {
                        confirmDefault = true
                    }) { Text(stringResource(R.string.ui_use_default)) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = editor.valid, onClick = { choose(editor.confirmedColor()) }) {
                Text(stringResource(R.string.ui_apply_color))
            }
        },
        dismissButton = {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.ui_cancel)) }
        }
    )
    if (confirmDefault &&
        reset != null
    ) {
        ConfirmDefaultsDialog(title, { confirmDefault = false }, reset)
    }
}

@Composable
private fun ColorSpectrum(editor: ColorEditorState, original: Int) {
    val hueDescription = stringResource(R.string.a11y_hue_saturation)
    val brightnessDescription = stringResource(R.string.a11y_brightness)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(StudioDimensions.ContentGap)
    ) {
        Canvas(
            Modifier.weight(1f).height(180.dp).clip(RoundedCornerShape(14.dp))
                .pointerInput(editor) {
                    detectTapGestures { p ->
                        editor.selectPoint(
                            p.x / size.width,
                            p.y / size.height
                        )
                    }
                }
                .pointerInput(editor) {
                    detectDragGestures { change, _ ->
                        editor.selectPoint(
                            change.position.x / size.width,
                            change.position.y / size.height
                        )
                        change.consume()
                    }
                }.semantics { contentDescription = hueDescription }
        ) {
            val hues = (0..HUE_SEGMENTS).map {
                Color.hsv((it * HUE_SEGMENT_DEGREES) % FULL_HUE, 1f, 1f)
            }
            drawRect(Brush.horizontalGradient(hues))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.White)))
            val point = Offset(
                editor.hue / MAX_HUE * size.width,
                (1f - editor.saturation) * size.height
            )
            drawCircle(Color.Black, 8.dp.toPx(), point, style = Stroke(4.dp.toPx()))
            drawCircle(Color.White, 8.dp.toPx(), point, style = Stroke(2.dp.toPx()))
        }
        BrightnessSpectrum(editor, brightnessDescription)
        ColorComparison(editor, original)
    }
}

@Composable
private fun BrightnessSpectrum(editor: ColorEditorState, brightnessDescription: String) {
    Canvas(
        Modifier.width(StudioDimensions.MinTouchTarget).height(180.dp)
            .clip(RoundedCornerShape(10.dp))
            .pointerInput(editor) {
                detectTapGestures { p -> editor.selectBrightness(p.y / size.height) }
            }
            .pointerInput(editor) {
                detectDragGestures { change, _ ->
                    editor.selectBrightness(change.position.y / size.height)
                    change.consume()
                }
            }.semantics {
                contentDescription = brightnessDescription
                progressBarRangeInfo = ProgressBarRangeInfo(editor.brightness, 0f..1f)
                setProgress { value ->
                    editor.selectBrightness(1f - value)
                    true
                }
            }
    ) {
        drawRect(
            Brush.verticalGradient(
                listOf(Color.hsv(editor.hue, editor.saturation, 1f), Color.Black)
            )
        )
        val y = (1f - editor.brightness) * size.height
        drawLine(Color.Black, Offset(0f, y), Offset(size.width, y), strokeWidth = 5.dp.toPx())
        drawLine(Color.White, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.dp.toPx())
    }
}

@Composable
private fun ColorComparison(editor: ColorEditorState, original: Int) {
    val selected = stringResource(R.string.a11y_selected_color)
    val previous = stringResource(R.string.a11y_original_color)
    val shape = RoundedCornerShape(10.dp)
    val sample = Modifier.fillMaxWidth().height(83.dp).clip(shape)
        .border(1.dp, MaterialTheme.colorScheme.outline, shape)
    Column(
        Modifier.width(StudioDimensions.SwatchSize),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(sample.background(editor.chosen).semantics { contentDescription = selected })
        Box(
            sample.background(Color(original)).clickable(role = Role.Button) {
                editor.select(original)
            }
                .semantics { contentDescription = previous }
        )
    }
}

@Composable
private fun ColorFields(editor: ColorEditorState) {
    OutlinedTextField(
        value = editor.hex,
        onValueChange = editor::editHex,
        label = { Text(stringResource(R.string.ui_hex)) },
        prefix = { Text("#") },
        singleLine = true,
        isError = !editor.validHex,
        modifier = Modifier.fillMaxWidth()
    )
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        editor.channels.forEachIndexed { index, channel ->
            OutlinedTextField(
                value = channel,
                onValueChange = { editor.editRgb(index, it) },
                label = { Text(listOf("R", "G", "B")[index]) },
                singleLine = true,
                isError = !ColorEditorState.channelValid(channel),
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun ColorSwatches(editor: ColorEditorState) {
    val personal = LocalPersonalPalette.current
    Text(stringResource(R.string.ui_preset_colors), style = MaterialTheme.typography.titleSmall)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        presetColors.forEach { color ->
            val description = stringResource(R.string.a11y_color_hex, colorHex(color))
            Box(
                swatch(color, editor.rgb)
                    .clickable(role = Role.Button) { editor.select(color) }
                    .semantics {
                        contentDescription = description
                        selected = color == editor.rgb
                    }
            )
        }
    }
    PersonalColorSwatches(editor, personal)
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun PersonalColorSwatches(editor: ColorEditorState, personal: PersonalPalette) {
    Text(stringResource(R.string.ui_my_colors), style = MaterialTheme.typography.titleSmall)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        personal.colors.forEach { color ->
            val description = stringResource(R.string.a11y_saved_color_hex, colorHex(color))
            Box(
                swatch(color, editor.rgb).combinedClickable(
                    onClick = { editor.select(color) },
                    role = Role.Button,
                    onLongClick = { personal.remove(color) },
                    onLongClickLabel = stringResource(R.string.a11y_remove_saved_color)
                ).semantics {
                    contentDescription = description
                    selected = color == editor.rgb
                }
            )
        }
        val description = stringResource(R.string.a11y_save_color)
        OutlinedButton(
            onClick = { personal.add(editor.rgb) },
            enabled =
            editor.valid && editor.rgb !in personal.colors,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.size(StudioDimensions.SwatchSize)
        ) {
            Text(
                "+",
                fontSize = 22.sp,
                modifier = Modifier.semantics {
                    contentDescription =
                        description
                }
            )
        }
    }
    if (personal.colors.isNotEmpty()) {
        Text(
            stringResource(R.string.ui_hold_a_saved_color_to_remove_it),
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun swatch(color: Int, selected: Int): Modifier {
    val shape = RoundedCornerShape(10.dp)
    val border = if (color ==
        selected
    ) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    return Modifier.size(StudioDimensions.SwatchSize).clip(shape).background(Color(color))
        .border(if (color == selected) 3.dp else 1.dp, border, shape)
}
