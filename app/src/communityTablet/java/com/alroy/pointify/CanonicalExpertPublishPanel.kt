package com.alroy.pointify

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.alroy.pointify.community.firebase.ExpertPreviewPublisher
import com.alroy.pointify.community.firebase.ExpertPreviewReview
import com.alroy.pointify.community.firebase.ExpertPreviewSubject
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class ExpertPublishStep { CLOSED, CHOOSE, REVIEW, ERROR, DONE }

@Composable
internal fun CanonicalExpertPublishPanel(publisher: ExpertPreviewPublisher) {
    var step by remember(publisher) { mutableStateOf(ExpertPublishStep.CLOSED) }
    var availableSlot by remember(publisher) { mutableStateOf<Int?>(null) }
    var review by remember(publisher) { mutableStateOf<ExpertPreviewReview?>(null) }
    var busy by remember(publisher) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                step = ExpertPublishStep.ERROR
            } finally {
                busy = false
            }
        }
    }

    fun generate(subject: ExpertPreviewSubject, animated: Boolean) = action {
        review = publisher.generate(checkNotNull(availableSlot), subject, animated)
        step = ExpertPublishStep.REVIEW
    }

    TextButton(enabled = !busy, onClick = {
        action {
            availableSlot = publisher.availableSlots().firstOrNull()
            step = ExpertPublishStep.CHOOSE
        }
    }) {
        Text(stringResource(R.string.pointify_expert_publish_entry))
    }

    if (step != ExpertPublishStep.CLOSED) {
        ExpertPublishDialog(
            step = step,
            busy = busy,
            canGenerate = availableSlot != null,
            item = review,
            onGenerate = ::generate,
            onPublish = { item ->
                action {
                    publisher.confirm(item, item.media)
                    review = null
                    step = ExpertPublishStep.DONE
                }
            },
            onClose = {
                review = null
                step = ExpertPublishStep.CLOSED
            }
        )
    }
}

@Composable
private fun ExpertPublishDialog(
    step: ExpertPublishStep,
    busy: Boolean,
    canGenerate: Boolean,
    item: ExpertPreviewReview?,
    onGenerate: (ExpertPreviewSubject, Boolean) -> Unit,
    onPublish: (ExpertPreviewReview) -> Unit,
    onClose: () -> Unit
) {
    val drawable = remember(item) { item?.let(::decodeCanonicalExpertReview) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(R.string.pointify_expert_publish_entry)) },
        text = {
            when {
                busy -> Text(stringResource(R.string.pointify_expert_publish_working))
                step == ExpertPublishStep.CHOOSE && canGenerate -> ExpertRecipeChoices(onGenerate)
                step == ExpertPublishStep.CHOOSE -> Text(
                    stringResource(R.string.pointify_expert_publish_no_slot)
                )
                step == ExpertPublishStep.REVIEW && drawable != null -> ExpertCanonicalDrawable(
                    drawable
                )
                step == ExpertPublishStep.DONE -> Text(
                    stringResource(R.string.pointify_expert_publish_done)
                )
                else -> Text(stringResource(R.string.pointify_expert_publish_error))
            }
        },
        confirmButton = {
            if (step == ExpertPublishStep.REVIEW && item != null && drawable != null) {
                TextButton(enabled = !busy, onClick = { onPublish(item) }) {
                    Text(stringResource(R.string.pointify_expert_publish_confirm))
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onClose) {
                Text(stringResource(R.string.ui_done))
            }
        }
    )
}

@Composable
private fun ExpertRecipeChoices(onGenerate: (ExpertPreviewSubject, Boolean) -> Unit) {
    var subject by remember { mutableStateOf(ExpertPreviewSubject.DRAGON) }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(stringResource(R.string.pointify_expert_publish_review_hint))
        ExpertPreviewSubject.entries.forEach {
            val label = when (it) {
                ExpertPreviewSubject.DRAGON -> R.string.pointify_expert_subject_dragon
                ExpertPreviewSubject.PENCIL -> R.string.pointify_expert_subject_pencil
                ExpertPreviewSubject.RING -> R.string.pointify_expert_subject_ring
                ExpertPreviewSubject.PENGUIN -> R.string.pointify_expert_subject_penguin
            }
            TextButton(onClick = { subject = it }) {
                Text(if (it == subject) "✓ " + stringResource(label) else stringResource(label))
            }
        }
        TextButton(onClick = { onGenerate(subject, false) }) {
            Text(stringResource(R.string.pointify_expert_prepare_png))
        }
        TextButton(onClick = { onGenerate(subject, true) }) {
            Text(stringResource(R.string.pointify_expert_prepare_gif))
        }
    }
}

private fun decodeCanonicalExpertReview(review: ExpertPreviewReview): Drawable? = runCatching {
    val media = review.media
    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(media.bytesCopy()))) {
            decoder,
            info,
            _
        ->
        require(
            info.mimeType == media.mime && info.size.width == media.canvasWidth &&
                info.size.height == media.canvasHeight
        )
        decoder.setOnPartialImageListener { false }
    }
}.getOrNull()

@Composable
private fun ExpertCanonicalDrawable(drawable: Drawable) {
    val description = stringResource(R.string.pointify_expert_publish_review_hint)
    DisposableEffect(drawable) {
        onDispose { (drawable as? AnimatedImageDrawable)?.stop() }
    }
    AndroidView(
        factory = { context ->
            ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        },
        modifier = Modifier.size(128.dp),
        update = {
            it.contentDescription = description
            if (it.drawable !== drawable) {
                it.setImageDrawable(drawable)
                (drawable as? AnimatedImageDrawable)?.start()
            }
        }
    )
}
