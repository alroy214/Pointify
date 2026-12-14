package com.alroy.pointify.designer

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.R
import kotlinx.coroutines.launch

internal val LocalLinkedMotionRequest = staticCompositionLocalOf<LinkedMotionRequest?> { null }

@Composable
internal fun ExpertLinkedMotionEntry(
    description: String,
    enabled: Boolean,
    spriteRequest: LinkedMotionRequest? = null
) {
    val injected = LocalLinkedMotionRequest.current
    val request = injected ?: spriteRequest ?: remember { NanoLinkedMotion() }
    key(description, request) {
        LinkedMotionControl(request, description, enabled)
    }
}

@Composable
internal fun BasicLinkedMotionEntry(description: String, enabled: Boolean) {
    var showPrompt by remember { mutableStateOf(false) }
    var animationPrompt by remember { mutableStateOf("") }

    if (description.isNotBlank()) {
        ExpertLinkedMotionEntry(description, enabled)
    } else if (showPrompt) {
        OutlinedTextField(
            value = animationPrompt,
            onValueChange = { animationPrompt = it },
            label = { Text(stringResource(R.string.designer_prompt)) },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("designer-animation-prompt")
        )
        ExpertLinkedMotionEntry(animationPrompt, enabled)
    } else {
        OutlinedButton(
            onClick = { showPrompt = true },
            enabled = enabled,
            modifier = Modifier.testTag("designer-open-animation")
        ) {
            Text(stringResource(R.string.designer_linked_generate))
        }
    }
}

@Composable
private fun LinkedMotionControl(
    request: LinkedMotionRequest,
    description: String,
    enabled: Boolean
) {
    val scope = rememberCoroutineScope()
    var working by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<LinkedMotionResult?>(null) }
    OutlinedButton(
        enabled = enabled && description.isNotBlank() && !working,
        modifier = Modifier.testTag("designer-linked-motion"),
        onClick = {
            working = true
            result = null
            scope.launch {
                try {
                    result = request.create(description)
                } finally {
                    working = false
                }
            }
        }
    ) {
        Text(stringResource(R.string.designer_linked_generate))
    }
    if (working) LinearProgressIndicator()
    when (val current = result) {
        is LinkedMotionResult.Ready -> {
            val preview = remember(current) { ExpertGifPreview.fromLinked(current.cursor) }
            ExpertGifPlayback(preview)
            Text(stringResource(R.string.designer_linked_local))
        }
        LinkedMotionResult.Unavailable -> Text(stringResource(R.string.designer_linked_unavailable))
        LinkedMotionResult.Unsupported -> Text(stringResource(R.string.designer_linked_unsupported))
        null -> Unit
    }
}
