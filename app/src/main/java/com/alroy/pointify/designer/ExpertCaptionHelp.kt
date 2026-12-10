package com.alroy.pointify.designer

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.R
import kotlinx.coroutines.launch

private sealed interface CaptionState {
    data object Idle : CaptionState
    data object Suggesting : CaptionState
    data object Unavailable : CaptionState
    data class Suggested(val text: String) : CaptionState
}

@Composable
internal fun ExpertCaptionHelp(
    session: DesignerSession,
    description: String,
    useWording: (String) -> Unit
) {
    var state by remember { mutableStateOf<CaptionState>(CaptionState.Idle) }
    val scope = rememberCoroutineScope()
    when (val current = state) {
        CaptionState.Suggesting -> LinearProgressIndicator(Modifier.fillMaxWidth())
        is CaptionState.Suggested -> {
            Text(stringResource(R.string.designer_expert_caption_review, current.text))
            TextButton(
                onClick = { useWording(current.text) },
                modifier = Modifier.testTag("designer-expert-accept-caption")
            ) {
                Text(stringResource(R.string.designer_expert_caption_use))
            }
        }
        else -> {
            if (current == CaptionState.Unavailable) {
                Text(stringResource(R.string.designer_expert_caption_failed))
            }
            TextButton(
                onClick = {
                    if (state != CaptionState.Suggesting) {
                        state = CaptionState.Suggesting
                        scope.launch {
                            val wording = session.suggestExpertCaption(description)
                            state =
                                wording?.let { CaptionState.Suggested(it) }
                                    ?: CaptionState.Unavailable
                        }
                    }
                },
                modifier = Modifier.testTag("designer-expert-suggest-caption")
            ) {
                Text(stringResource(R.string.designer_expert_caption_suggest))
            }
        }
    }
}
