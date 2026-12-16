package com.alroy.pointify.designer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.alroy.pointify.R
import kotlinx.coroutines.CancellationException

@Composable
internal fun rememberExpertVocabulary(
    session: ExpertRasterSession,
    input: String
): ExpertPromptReport? {
    val checked by produceState<ExpertPromptReport?>(null, session, input) {
        value = if (session.validatesVocabulary && input.isNotBlank()) {
            try {
                session.inspectPrompt(input)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ExpertPromptReport(input, emptyList(), null)
            }
        } else {
            null
        }
    }
    return checked?.takeIf { it.original == input }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExpertVocabularyFeedback(report: ExpertPromptReport) {
    FlowRow(
        Modifier.testTag("expert-vocabulary"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        report.words.forEach { token -> ExpertWordChip(token) }
    }
    if (report.modelPrompt == null) {
        val message = when {
            report.overLimit -> R.string.expert_vocabulary_limit
            report.words.isEmpty() -> R.string.expert_vocabulary_unavailable
            else -> R.string.expert_vocabulary_replace
        }
        Text(stringResource(message), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ExpertWordChip(token: ExpertPromptWord) {
    val palette = MaterialTheme.colorScheme
    val state = if (token.supported) {
        R.string.expert_vocabulary_supported
    } else {
        R.string.expert_vocabulary_unknown
    }
    val accessible = stringResource(state, token.display)
    val content = if (token.supported) palette.onTertiaryContainer else palette.onErrorContainer
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (token.supported) palette.tertiaryContainer else palette.errorContainer,
        contentColor = content
    ) {
        Row(
            Modifier.clearAndSetSemantics { contentDescription = accessible }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(if (token.supported) "✓" else "×", style = MaterialTheme.typography.labelMedium)
            Text(token.display, style = MaterialTheme.typography.labelMedium)
        }
    }
}
