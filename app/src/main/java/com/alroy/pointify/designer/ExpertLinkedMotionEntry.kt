package com.alroy.pointify.designer

import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.R
import kotlinx.coroutines.launch

internal val LocalLinkedMotionRequest = staticCompositionLocalOf<LinkedMotionRequest?> { null }

@Composable
internal fun ExpertLinkedMotionEntry(description: String, enabled: Boolean) {
    val context = LocalContext.current
    val enabledInBuild = context.resources.getBoolean(R.bool.pointify_local_linked_motion)
    val injected = LocalLinkedMotionRequest.current
    if (enabledInBuild || injected != null) {
        val request = injected ?: remember { NanoLinkedMotion() }
        key(description, request) {
            LinkedMotionControl(request, description, enabled)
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
