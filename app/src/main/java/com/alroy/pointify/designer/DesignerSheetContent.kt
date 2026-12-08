package com.alroy.pointify.designer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.ActionGlyph
import com.alroy.pointify.PointerPreview
import com.alroy.pointify.R
import com.alroy.pointify.StudioGlyph
import com.alroy.pointify.core.DesignerCandidateParser
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesignerHeader(dismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    listOf(colors.primaryContainer, colors.surfaceContainerLow)
                )
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.designer_title),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall
            )
            TextButton(onClick = dismiss) { Text(stringResource(R.string.designer_close)) }
        }
        Text(
            stringResource(R.string.designer_subtitle),
            style = MaterialTheme.typography.bodyMedium
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DesignerPill(R.string.designer_on_device)
            DesignerPill(R.string.designer_privacy)
            DesignerPill(R.string.designer_experimental)
        }
    }
}

@Composable
private fun DesignerPill(label: Int) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            stringResource(label),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium
        )
    }
}

@Composable
internal fun DesignerPrompt(
    candidate: PointerDesign?,
    images: LocalImages,
    description: String,
    changeDescription: (String) -> Unit,
    expert: Boolean,
    changeExpert: (Boolean) -> Unit,
    use: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    generate: (String, Boolean) -> Unit
) {
    OutlinedTextField(
        value = description,
        onValueChange = { changeDescription(it.take(DesignerCandidateParser.MAX_PROMPT)) },
        label = { Text(stringResource(R.string.designer_prompt)) },
        trailingIcon = {
            if (description.isNotEmpty()) {
                TextButton(onClick = { changeDescription("") }) {
                    Text(stringResource(R.string.designer_clear))
                }
            }
        },
        shape = RoundedCornerShape(16.dp),
        minLines = 2,
        maxLines = 4,
        modifier = Modifier.fillMaxWidth()
    )
    DesignerSuggestions(description, changeDescription)
    DesignerExpert(expert, changeExpert)
    if (candidate != null) {
        DesignerCandidate(candidate, images, description.isNotBlank(), use, dismiss) {
            generate(description, expert)
        }
    } else {
        DesignerGenerateButton(description, expert, generate)
    }
}

@Composable
private fun DesignerGenerateButton(
    description: String,
    expert: Boolean,
    generate: (String, Boolean) -> Unit
) {
    Button(
        onClick = { generate(description, expert) },
        enabled = description.isNotBlank(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    ) {
        ActionGlyph(StudioGlyph.Sparkles)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.designer_generate))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesignerSuggestions(description: String, changeDescription: (String) -> Unit) {
    Text(stringResource(R.string.designer_suggestions), style = MaterialTheme.typography.titleSmall)
    val suggestions = listOf(
        R.string.designer_suggestion_minimal,
        R.string.designer_suggestion_glass,
        R.string.designer_suggestion_retro,
        R.string.designer_suggestion_cute,
        R.string.designer_suggestion_dex
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        suggestions.forEach { label ->
            val value = stringResource(label)
            FilterChip(
                selected = description == value,
                onClick = { changeDescription(value) },
                label = { Text(value) }
            )
        }
    }
}

@Composable
private fun DesignerExpert(expert: Boolean, changeExpert: (Boolean) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = expert, onCheckedChange = changeExpert)
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.designer_expert),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    stringResource(R.string.designer_expert_description),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesignerCandidate(
    candidate: PointerDesign,
    images: LocalImages,
    canRegenerate: Boolean,
    use: (PointerDesign) -> Unit,
    dismiss: () -> Unit,
    regenerate: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(112.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center
                ) {
                    PointerPreview(candidate, images, Modifier.size(96.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.designer_candidate),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        stringResource(R.string.designer_candidate_description),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { use(candidate) }) {
                    Text(stringResource(R.string.designer_use))
                }
                OutlinedButton(onClick = regenerate, enabled = canRegenerate) {
                    Text(stringResource(R.string.designer_regenerate))
                }
                TextButton(onClick = dismiss) {
                    Text(stringResource(R.string.designer_keep_editing))
                }
            }
        }
    }
}

@Composable
internal fun DesignerProgress(state: DesignerState, dismiss: () -> Unit, check: () -> Unit) {
    LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(
        stringResource(
            if (state.phase == DesignerPhase.GENERATING) {
                R.string.designer_generating
            } else {
                R.string.designer_preparing
            }
        )
    )
    state.downloadedBytes?.let { bytes ->
        val downloaded = android.text.format.Formatter.formatFileSize(LocalContext.current, bytes)
        Text(stringResource(R.string.designer_downloaded, downloaded))
    }
    if (state.phase == DesignerPhase.GENERATING) {
        TextButton(onClick = dismiss) { Text(stringResource(R.string.designer_cancel_generation)) }
    } else {
        Text(stringResource(R.string.designer_continue_hint))
        TextButton(onClick = dismiss) { Text(stringResource(R.string.designer_continue)) }
    }
    if (state.phase == DesignerPhase.DOWNLOADING && state.downloadedBytes == null) {
        TextButton(onClick = check) { Text(stringResource(R.string.designer_retry)) }
    }
}
