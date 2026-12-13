package com.alroy.pointify.designer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.R

internal enum class DesignerInput { NANO, FREE_TEXT, GUIDED, DIRECT }

internal fun selectDesignerInput(
    available: List<DesignerInput>,
    requested: DesignerInput?,
    nanoReady: Boolean
): DesignerInput? = requested?.takeIf(available::contains)
    ?: DesignerInput.NANO.takeIf { nanoReady && it in available }
    ?: available.firstOrNull { it != DesignerInput.NANO }
    ?: available.firstOrNull()

/** Manual tools are not an automatic fallback for a prompt. */
internal fun selectBasicDesignerInput(
    available: List<DesignerInput>,
    requested: DesignerInput?,
    nanoReady: Boolean
): DesignerInput? = requested?.takeIf(available::contains)
    ?: DesignerInput.NANO.takeIf { nanoReady && it in available }
    ?: DesignerInput.FREE_TEXT.takeIf(available::contains)

@Composable
internal fun DesignerInputPicker(
    options: List<DesignerInput>,
    selected: DesignerInput?,
    choose: (DesignerInput) -> Unit
) {
    if (options.isEmpty() || (options.size == 1 && selected != null)) return
    Text(
        stringResource(R.string.designer_input_choice),
        style = MaterialTheme.typography.titleSmall
    )
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        options.forEach { option ->
            FilterChip(
                selected = selected == option,
                onClick = { choose(option) },
                modifier = Modifier.testTag("designer-input-${option.name}"),
                label = { Text(stringResource(option.label())) }
            )
        }
    }
}

private fun DesignerInput.label() = when (this) {
    DesignerInput.NANO -> R.string.designer_input_nano
    DesignerInput.FREE_TEXT -> R.string.designer_input_free_text
    DesignerInput.GUIDED -> R.string.designer_input_guided
    DesignerInput.DIRECT -> R.string.designer_input_direct
}
