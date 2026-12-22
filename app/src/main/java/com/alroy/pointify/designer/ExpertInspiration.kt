package com.alroy.pointify.designer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringArrayResource
import com.alroy.pointify.R
import kotlinx.coroutines.CancellationException

internal data class DesignerSuggestion(val label: String, val value: String)

internal data class ExpertInspiration(
    val pending: Boolean,
    val suggestions: List<DesignerSuggestion> = emptyList()
)

private val expertInspirationPrompts = listOf(
    "red fire",
    "blue ice",
    "green leaf",
    "white star",
    "black cat",
    "pink flower"
)

internal suspend fun verifiedExpertInspiration(
    labels: List<String>,
    inspect: suspend (String) -> ExpertPromptReport?
): List<DesignerSuggestion> = expertInspirationPrompts.mapIndexedNotNull { index, prompt ->
    val report = try {
        inspect(prompt)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    report?.modelPrompt?.takeIf { it == prompt }?.let {
        DesignerSuggestion(labels.getOrNull(index)?.takeIf(String::isNotBlank) ?: prompt, prompt)
    }
}

@Composable
internal fun rememberExpertInspiration(session: ExpertRasterSession): ExpertInspiration {
    val labels = stringArrayResource(R.array.expert_inspiration_labels).toList()
    val initial = ExpertInspiration(pending = session.validatesVocabulary)
    val suggestions by produceState(initial, session, labels) {
        value = initial
        if (session.validatesVocabulary) {
            val accepted = verifiedExpertInspiration(labels, session::inspectPrompt)
            value = ExpertInspiration(false, accepted)
        }
    }
    return suggestions
}
