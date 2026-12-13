package com.alroy.pointify.designer

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Outcome { NONE, GENERATING, PREVIEW_FAILED, REQUESTING, REQUESTED, TRIAL_FAILED }

@Composable
internal fun ExpertGifPanel(draft: ExpertRasterDraft, dismiss: () -> Unit) {
    val actions = LocalExpertGifActions.current ?: return
    val scope = rememberCoroutineScope()
    var preview by remember(draft) { mutableStateOf<ExpertGifPreview?>(null) }
    var status by remember(draft) { mutableStateOf(Outcome.NONE) }
    val busy = status == Outcome.GENERATING || status == Outcome.REQUESTING
    val candidate = preview
    if (candidate == null) {
        OutlinedButton(
            enabled = !busy,
            onClick = {
                status = Outcome.GENERATING
                scope.launch {
                    preview = attempt { ExpertGifPreview.from(draft) }
                    status = if (preview == null) Outcome.PREVIEW_FAILED else Outcome.NONE
                }
            },
            modifier = Modifier.testTag("designer-gif-generate")
        ) { Text(stringResource(R.string.designer_gif_generate)) }
    } else {
        ExpertGifPlayback(candidate)
        ExpertCommunityReviewButton(draft, animated = true, dismiss = dismiss)
        val trial = actions.trial
        if (trial == null) {
            Text(stringResource(R.string.designer_gif_unavailable))
        } else {
            OutlinedButton(
                enabled = !busy && status != Outcome.REQUESTED,
                onClick = {
                    status = Outcome.REQUESTING
                    scope.launch {
                        val requested = attempt { trial(candidate) } == true
                        status = if (requested) Outcome.REQUESTED else Outcome.TRIAL_FAILED
                    }
                },
                modifier = Modifier.testTag("designer-gif-try")
            ) { Text(stringResource(R.string.designer_gif_try)) }
        }
    }
    ExpertGifOutcome(status)
}

@Composable
private fun ExpertGifPlayback(candidate: ExpertGifPreview) {
    val frames = remember(candidate) {
        candidate.clip.frames.indices.map { candidate.bitmap(it).asImageBitmap() }
    }
    var index by remember(candidate) { mutableIntStateOf(0) }
    LaunchedEffect(candidate) {
        while (true) {
            delay(candidate.clip.frames[index].delayMs)
            index = (index + 1) % frames.size
        }
    }
    Image(
        frames[index],
        stringResource(R.string.designer_gif_preview),
        Modifier.size(112.dp).testTag("designer-gif-preview")
    )
}

@Composable
private fun ExpertGifOutcome(status: Outcome) {
    when (status) {
        Outcome.GENERATING, Outcome.REQUESTING -> LinearProgressIndicator()
        Outcome.PREVIEW_FAILED -> Text(
            stringResource(R.string.designer_gif_preview_failed),
            Modifier.testTag("designer-gif-preview-failed")
        )
        Outcome.TRIAL_FAILED -> Text(
            stringResource(R.string.designer_gif_trial_failed),
            Modifier.testTag("designer-gif-trial-failed")
        )
        Outcome.REQUESTED -> Text(stringResource(R.string.designer_gif_requested))
        Outcome.NONE -> Unit
    }
}

private suspend fun <T> attempt(action: suspend () -> T): T? = try {
    action()
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}
