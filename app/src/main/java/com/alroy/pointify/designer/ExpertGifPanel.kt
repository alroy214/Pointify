package com.alroy.pointify.designer

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

private enum class Outcome {
    NONE,
    GENERATING,
    PREVIEW_FAILED,
    FLAME_UNAVAILABLE,
    REQUESTING,
    REQUESTED,
    TRIAL_FAILED
}

@Composable
internal fun ExpertGifPanel(draft: ExpertRasterDraft, dismiss: () -> Unit) {
    val actions = LocalExpertGifActions.current ?: return
    val scope = rememberCoroutineScope()
    var preview by remember(draft) { mutableStateOf<ExpertGifPreview?>(null) }
    var status by remember(draft) { mutableStateOf(Outcome.NONE) }
    val busy = status == Outcome.GENERATING || status == Outcome.REQUESTING
    val generate: (Boolean) -> Unit = { flame ->
        status = Outcome.GENERATING
        scope.launch {
            preview = attempt {
                if (flame) ExpertGifPreview.fromFlame(draft) else ExpertGifPreview.from(draft)
            }
            status = when {
                preview != null -> Outcome.NONE
                flame -> Outcome.FLAME_UNAVAILABLE
                else -> Outcome.PREVIEW_FAILED
            }
        }
    }
    val candidate = preview
    if (candidate == null) {
        ExpertGifChoices(busy, draft.flameMotion != null, generate)
    } else {
        ExpertGifPlayback(candidate)
        ExpertGifSourceLabel(draft, candidate.localFlameOnly, dismiss)
        if (draft.flameMotion != null) {
            TextButton(
                enabled = !busy,
                onClick = {
                    preview = null
                    status = Outcome.NONE
                },
                modifier = Modifier.testTag("designer-gif-choose-motion")
            ) { Text(stringResource(R.string.designer_choose_motion)) }
        }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpertGifChoices(busy: Boolean, canTryFlame: Boolean, generate: (Boolean) -> Unit) {
    FlowRow {
        if (canTryFlame) {
            OutlinedButton(
                enabled = !busy,
                onClick = { generate(true) },
                modifier = Modifier.testTag("designer-gif-generate-flame")
            ) { Text(stringResource(R.string.designer_gif_flame)) }
        }
        OutlinedButton(
            enabled = !busy,
            onClick = { generate(false) },
            modifier = Modifier.testTag("designer-gif-generate")
        ) {
            val label = if (canTryFlame) {
                R.string.designer_gif_pulse
            } else {
                R.string.designer_gif_generate
            }
            Text(stringResource(label))
        }
    }
}

@Composable
private fun ExpertGifSourceLabel(
    draft: ExpertRasterDraft,
    localFlameOnly: Boolean,
    dismiss: () -> Unit
) {
    if (localFlameOnly) {
        Text(
            stringResource(R.string.designer_flame_local_only),
            Modifier.testTag("designer-gif-flame-local")
        )
    } else {
        ExpertCommunityReviewButton(draft, animated = true, dismiss = dismiss)
    }
}

@Composable
internal fun ExpertGifPlayback(candidate: ExpertGifPreview) {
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
        Outcome.FLAME_UNAVAILABLE -> Text(
            stringResource(R.string.designer_flame_unavailable),
            Modifier.testTag("designer-gif-flame-unavailable")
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
