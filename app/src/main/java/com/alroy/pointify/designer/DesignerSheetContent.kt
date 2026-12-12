package com.alroy.pointify.designer

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.ActionGlyph
import com.alroy.pointify.PointerPreview
import com.alroy.pointify.R
import com.alroy.pointify.StudioGlyph
import com.alroy.pointify.core.DesignerCandidateParser
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign

@Composable
internal fun DesignerHeader(dismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().testTag("designer-banner").background(
            Brush.horizontalGradient(listOf(colors.primaryContainer, colors.surfaceContainerLow))
        ).padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ActionGlyph(StudioGlyph.Sparkles)
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.designer_title),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                stringResource(R.string.designer_on_device),
                style = MaterialTheme.typography.labelSmall
            )
        }
        IconButton(onClick = dismiss, modifier = Modifier.testTag("designer-close")) {
            Icon(
                painter = painterResource(R.drawable.ic_action_close_designer),
                contentDescription = stringResource(R.string.designer_close)
            )
        }
    }
}

@Composable
internal fun DesignerPrompt(
    candidate: PointerDesign?,
    images: LocalImages,
    description: String,
    changeDescription: (String) -> Unit,
    clear: () -> Unit,
    openExpert: (() -> Unit)?,
    guided: Boolean = false,
    unsupportedGuidedInput: Boolean = false
) {
    if (candidate != null) DesignerCandidate(candidate, images)
    if (guided) {
        GuidedBasicFields(changeDescription, clear, unsupportedGuidedInput)
        DesignerExpert(openExpert)
        return
    }
    OutlinedTextField(
        value = description,
        onValueChange = { changeDescription(it.take(DesignerCandidateParser.MAX_PROMPT)) },
        label = { Text(stringResource(R.string.designer_prompt)) },
        shape = RoundedCornerShape(16.dp),
        minLines = 2,
        maxLines = 4,
        modifier = Modifier.fillMaxWidth().testTag("designer-prompt")
    )
    if (description.isNotEmpty() || candidate != null) {
        TextButton(onClick = clear, modifier = Modifier.testTag("designer-clear")) {
            Text(stringResource(R.string.designer_clear))
        }
    }
    DesignerSuggestions(description, changeDescription)
    DesignerExpert(openExpert)
}

@Composable
internal fun <T> DesignerFooter(
    candidate: T?,
    canGenerate: Boolean,
    use: (T) -> Unit,
    generate: () -> Unit
) {
    HorizontalDivider()
    Row(
        Modifier.fillMaxWidth().testTag(
            "designer-footer"
        ).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (candidate != null) {
            OutlinedButton(
                onClick = generate,
                enabled = canGenerate,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("designer-regenerate")
            ) {
                Text(stringResource(R.string.designer_regenerate))
            }
        }
        Button(
            onClick = { if (candidate != null) use(candidate) else generate() },
            enabled = candidate != null || canGenerate,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(
                if (candidate != null) "designer-use" else "designer-generate"
            )
        ) {
            Text(
                stringResource(
                    if (candidate != null) R.string.designer_use else R.string.designer_generate
                )
            )
        }
    }
}

private const val SUGGESTION_BATCH_SIZE = 3

@Composable
internal fun DesignerSuggestions(description: String, changeDescription: (String) -> Unit) {
    var start by remember { mutableIntStateOf(0) }
    val suggestions = listOf(
        R.string.designer_suggestion_minimal,
        R.string.designer_suggestion_glass,
        R.string.designer_suggestion_retro,
        R.string.designer_suggestion_cute,
        R.string.designer_suggestion_dex
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.designer_suggestions),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall
        )
        TextButton(
            onClick = { start = (start + SUGGESTION_BATCH_SIZE) % suggestions.size },
            modifier = Modifier.testTag("designer-refresh-suggestions")
        ) { Text(stringResource(R.string.designer_refresh_suggestions)) }
    }
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        List(SUGGESTION_BATCH_SIZE) {
            suggestions[(start + it) % suggestions.size]
        }.forEach { label ->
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
internal fun DesignerExpert(open: (() -> Unit)?, checked: Boolean = false) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = checked,
                modifier = Modifier.testTag("designer-expert-toggle"),
                onCheckedChange = open?.let { action ->
                    { action() }
                },
                enabled =
                open != null
            )
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.designer_expert),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    stringResource(
                        if (open ==
                            null
                        ) {
                            R.string.designer_expert_description
                        } else {
                            R.string.designer_on_device
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun DesignerCandidate(candidate: PointerDesign, images: LocalImages) {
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
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primaryContainer,
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                )
                            )
                        ),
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
