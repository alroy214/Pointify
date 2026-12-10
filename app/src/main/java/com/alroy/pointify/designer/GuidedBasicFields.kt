package com.alroy.pointify.designer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.R
import com.alroy.pointify.core.Shape
import com.alroy.pointify.displayLabel

@Composable
internal fun GuidedBasicFields(
    onRequest: (String) -> Unit,
    clear: () -> Unit,
    unsupported: Boolean
) {
    var shape by rememberSaveable { mutableStateOf("") }
    var fill by rememberSaveable { mutableStateOf("") }
    var outline by rememberSaveable { mutableStateOf("") }
    var size by rememberSaveable { mutableStateOf("") }
    var stroke by rememberSaveable { mutableStateOf("") }
    var opacity by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val request = guidedBasicFieldRequest(shape, fill, outline, size, stroke, opacity)
    LaunchedEffect(request) { onRequest(request) }
    Text(
        stringResource(R.string.designer_guided_title),
        style = MaterialTheme.typography.titleSmall
    )
    Text(stringResource(R.string.designer_guided_help))
    if (unsupported) {
        Text(
            stringResource(R.string.designer_guided_invalid),
            color = MaterialTheme.colorScheme.error
        )
    }
    GuidedShapePicker(shape) { shape = it }
    GuidedField(fill, { fill = it }, R.string.designer_guided_fill, "fill")
    GuidedField(outline, { outline = it }, R.string.designer_guided_outline, "outline")
    TextButton(onClick = { advanced = !advanced }) {
        Text(stringResource(R.string.designer_guided_advanced))
    }
    if (advanced) {
        GuidedField(size, { size = it }, R.string.designer_guided_size, "size")
        GuidedField(stroke, { stroke = it }, R.string.designer_guided_stroke, "stroke")
        GuidedField(opacity, { opacity = it }, R.string.designer_guided_opacity, "opacity")
    }
    if (request.isNotEmpty()) {
        TextButton(
            onClick = {
                shape = ""
                fill = ""
                outline = ""
                size = ""
                stroke = ""
                opacity = ""
                clear()
            },
            modifier = Modifier.testTag("designer-clear")
        ) { Text(stringResource(R.string.designer_clear)) }
    }
}

internal fun guidedBasicFieldRequest(
    shape: String,
    fill: String,
    outline: String,
    size: String,
    stroke: String,
    opacity: String
): String {
    val fields = mapOf(
        "shape" to shape,
        "fill" to fill,
        "outline" to outline,
        "size" to size,
        "stroke" to stroke,
        "opacity" to opacity
    )
    return when {
        shape.isBlank() -> ""
        fields.values.any { value -> value.any { it == ';' || it == '=' } } -> "invalid"
        else -> fields.filterValues(
            String::isNotBlank
        ).entries.joinToString("; ") { (name, value) ->
            "$name=${value.trim()}"
        }
    }
}

@Composable
private fun GuidedField(value: String, set: (String) -> Unit, label: Int, tag: String) {
    OutlinedTextField(
        value = value,
        onValueChange = { set(it.take(MAX_GUIDED_FIELD_LENGTH)) },
        label = { Text(stringResource(label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("designer-guided-$tag")
    )
}

@Composable
private fun GuidedShapePicker(shape: String, setShape: (String) -> Unit) {
    var selecting by remember { mutableStateOf(false) }
    val selected = Shape.entries.firstOrNull { it.name == shape }
    Box {
        TextButton(
            onClick = { selecting = true },
            modifier = Modifier.testTag("designer-guided-shape-select")
        ) {
            Text(
                if (selected !=
                    null
                ) {
                    selected.displayLabel()
                } else {
                    stringResource(R.string.designer_guided_choose)
                }
            )
        }
        DropdownMenu(expanded = selecting, onDismissRequest = { selecting = false }) {
            Shape.entries.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.displayLabel()) },
                    onClick = {
                        setShape(item.name)
                        selecting = false
                    }
                )
            }
        }
    }
    GuidedField(shape, setShape, R.string.designer_guided_shape, "shape")
}

private const val MAX_GUIDED_FIELD_LENGTH = 64
