package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.engine.AdaptiveScalingService

@Composable
internal fun DisplayScalingPanel(
    modifier: Modifier,
    draft: PointerDesign,
    reset: () -> Unit,
    edit: (PointerDesign) -> Unit,
    copyDiagnostics: () -> Unit,
    automaticEnabled: Boolean,
    openScalingSettings: () -> Unit
) {
    Column(Modifier.fillMaxWidth().testTag("studio-detail-end")) {
        Panel(stringResource(R.string.ui_display_scaling), reset = reset, modifier = modifier) {
            val range = draft.externalMultiplierRange
            val min = range.start * PointerLimits.PERCENT
            val max = range.endInclusive * PointerLimits.PERCENT
            ValueSlider(
                stringResource(R.string.display_external_title),
                draft.externalMultiplier * PointerLimits.PERCENT,
                min..max,
                SliderValueFormat.Percent
            ) {
                edit(draft.withExternalMultiplier(it / PointerLimits.PERCENT))
            }
            DisplayScalingGuidance(
                AdaptiveScalingService.isSupported(),
                automaticEnabled,
                openScalingSettings
            )
            TextButton(onClick = copyDiagnostics) {
                Text(stringResource(R.string.ui_copy_display_diagnostics))
            }
        }
    }
}

@Composable
internal fun DisplayScalingGuidance(
    supported: Boolean,
    automaticEnabled: Boolean,
    openScalingSettings: () -> Unit
) {
    val message = when {
        !supported -> R.string.display_profile_global_note
        !automaticEnabled -> R.string.display_scaling_auto_off
        else -> R.string.adaptive_scaling_experimental_note
    }
    Text(
        stringResource(message),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (supported) {
        TextButton(onClick = openScalingSettings) {
            Text(stringResource(R.string.display_scaling_settings))
        }
    }
}
