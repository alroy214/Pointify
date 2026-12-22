package com.alroy.pointify.designer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringArrayResource
import com.alroy.pointify.R
import com.alroy.pointify.core.DesignerCandidateParser
import kotlinx.coroutines.CancellationException

internal data class DesignerSuggestion(val label: String, val value: String)

internal data class ExpertInspiration(
    val pending: Boolean,
    val suggestions: List<DesignerSuggestion> = emptyList()
)

private val regularInspirationIntents = listOf(
    "Arrow" to "FF0000",
    "Diamond" to "0000FF",
    "Ring" to "00FF00",
    "Cross" to "FFFFFF",
    "Triangle" to "8B5CF6",
    "Dot" to "FF0000"
)

/** The same explicit shape/slot parser as Free Text; no guessed model result or default color. */
internal fun verifiedRegularInspiration(labels: List<String>): List<DesignerSuggestion> =
    regularInspirationIntents.mapIndexedNotNull { index, expected ->
        val label = labels.getOrNull(index) ?: return@mapIndexedNotNull null
        if (label.isBlank()) return@mapIndexedNotNull null
        val intent = FreeTextCursor.candidate(label) { null } ?: return@mapIndexedNotNull null
        if (intent.shape != expected.first || intent.fillRgb != expected.second ||
            DesignerCandidateParser.parse(intent.wire()) == null
        ) {
            null
        } else {
            DesignerSuggestion(label, label)
        }
    }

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
    val label = labels.getOrNull(index) ?: return@mapIndexedNotNull null
    if (label.isBlank()) return@mapIndexedNotNull null
    val report = try {
        inspect(label)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    // Word order can differ by language. Generation uses the lexicon's actual modelPrompt;
    // the displayed/input text stays in the selected locale and must compile to the same words.
    report?.modelPrompt?.takeIf { it.split(' ').sorted() == prompt.split(' ').sorted() }?.let {
        DesignerSuggestion(label, label)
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
