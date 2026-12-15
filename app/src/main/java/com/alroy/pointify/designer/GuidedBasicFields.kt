package com.alroy.pointify.designer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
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
    unsupported: Boolean,
    enabled: Boolean = true
) {
    var shape by rememberSaveable { mutableStateOf("") }
    var fill by rememberSaveable { mutableStateOf("") }
    var outline by rememberSaveable { mutableStateOf("") }
    val request = guidedBasicFieldRequest(shape, fill, outline, "", "", "")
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
    GuidedShapePicker(shape, enabled) { shape = it }
    GuidedColorPicker(fill, {
        fill = it
    }, R.string.designer_guided_fill, "fill", allowNone = false, enabled = enabled)
    GuidedColorPicker(
        outline,
        { outline = it },
        R.string.designer_guided_outline,
        "outline",
        allowNone = true,
        enabled = enabled
    )
    if (request.isNotEmpty()) {
        TextButton(
            onClick = {
                shape = ""
                fill = ""
                outline = ""
                clear()
            },
            enabled = enabled,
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

private val manualColors = mapOf(
    "" to R.string.designer_guided_color_default,
    "black" to R.string.designer_guided_color_black,
    "white" to R.string.designer_guided_color_white,
    "blue" to R.string.designer_guided_color_blue,
    "red" to R.string.designer_guided_color_red,
    "green" to R.string.designer_guided_color_green,
    "purple" to R.string.designer_guided_color_purple,
    "none" to R.string.designer_guided_color_none
)

@Composable
private fun GuidedColorPicker(
    value: String,
    set: (String) -> Unit,
    label: Int,
    tag: String,
    allowNone: Boolean,
    enabled: Boolean
) {
    var selecting by remember { mutableStateOf(false) }
    Text(stringResource(label))
    Box {
        TextButton(
            onClick = { selecting = true },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("designer-guided-$tag")
        ) { Text(stringResource(manualColors.getValue(value))) }
        DropdownMenu(expanded = selecting, onDismissRequest = { selecting = false }) {
            manualColors.forEach { (key, name) ->
                if (key != "none" || allowNone) {
                    DropdownMenuItem(
                        text = { Text(stringResource(name)) },
                        onClick = {
                            set(key)
                            selecting = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun GuidedShapePicker(shape: String, enabled: Boolean, setShape: (String) -> Unit) {
    var selecting by remember { mutableStateOf(false) }
    val selected = Shape.entries.firstOrNull { it.name == shape }
    Box {
        TextButton(
            onClick = { selecting = true },
            enabled = enabled,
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
}
