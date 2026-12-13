package com.alroy.pointify

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.alroy.pointify.community.firebase.ExpertRecipeJob
import com.alroy.pointify.community.firebase.ExpertRecipePublicationClient
import com.alroy.pointify.community.firebase.ExpertRecipeReview
import com.alroy.pointify.community.firebase.SubmittedExpertSlot
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val PUBLIC_CANDIDATE_EDGE = 18

private enum class RecipeReviewStage { CLOSED, PENDING, READY, ERROR, DONE }

@Composable
internal fun RemoteExpertRecipePanel(
    client: ExpertRecipePublicationClient,
    slot: SubmittedExpertSlot,
    onPublished: () -> Unit
) {
    var stage by remember(client, slot) { mutableStateOf(RecipeReviewStage.CLOSED) }
    var review by remember(client, slot) { mutableStateOf<ExpertRecipeReview?>(null) }
    var busy by remember(client, slot) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun action(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                runExpertPanelAction(onError = { stage = RecipeReviewStage.ERROR }, action = block)
            } finally {
                busy = false
            }
        }
    }
    var pending by remember(client, slot) { mutableStateOf<ExpertRecipeJob?>(null) }
    var refreshGeneration by remember(client, slot) { mutableStateOf(0) }
    suspend fun show(state: ExpertRecipeJob) {
        stage = when (state.status) {
            "ready_for_review" -> {
                review = client.review(state.id)
                RecipeReviewStage.READY
            }
            "published" -> RecipeReviewStage.DONE
            "expired" -> RecipeReviewStage.ERROR
            else -> RecipeReviewStage.PENDING
        }
    }
    fun refresh() = action {
        review = null
        pending = null
        refreshGeneration++
        val before = client.state(slot.slot, slot.ownerUid)
        val state = if (before.status == "submitted" || before.status == "waiting_for_retry") {
            client.dispatch(slot.slot, slot.ownerUid)
            client.state(slot.slot, slot.ownerUid)
        } else {
            before
        }
        show(state)
        if (stage == RecipeReviewStage.PENDING) pending = state
    }
    LaunchedEffect(client, slot, pending, refreshGeneration) {
        val original = pending ?: return@LaunchedEffect
        runExpertPanelAction(onError = { stage = RecipeReviewStage.ERROR }) {
            show(client.awaitReview(slot.slot, slot.ownerUid, original))
        }
    }
    TextButton(enabled = !busy, onClick = ::refresh) {
        Text(stringResource(R.string.expert_recipe_check))
    }
    if (stage != RecipeReviewStage.CLOSED) {
        RecipeReviewDialog(stage, review, busy, refresh = ::refresh, publish = { approved ->
            action {
                client.confirm(approved)
                onPublished()
                stage = RecipeReviewStage.DONE
                review = null
            }
        }, close = {
            pending = null
            stage = RecipeReviewStage.CLOSED
            review = null
        })
    }
}

private suspend fun runExpertPanelAction(onError: () -> Unit, action: suspend () -> Unit) {
    try {
        action()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        onError()
    }
}

@Composable
private fun RecipeReviewDialog(
    stage: RecipeReviewStage,
    review: ExpertRecipeReview?,
    busy: Boolean,
    refresh: () -> Unit,
    publish: (ExpertRecipeReview) -> Unit,
    close: () -> Unit
) {
    val drawable = remember(review) { review?.let(::decodeExpertRecipeReview) }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.expert_recipe_check)) },
        text = {
            when {
                busy -> Text(stringResource(R.string.pointify_expert_publish_working))
                stage == RecipeReviewStage.PENDING -> Text(
                    stringResource(R.string.expert_recipe_queued)
                )
                stage == RecipeReviewStage.DONE -> Text(
                    stringResource(R.string.pointify_expert_publish_done)
                )
                stage == RecipeReviewStage.READY && drawable != null -> RecipeDrawable(
                    drawable,
                    stringResource(R.string.designer_candidate)
                )
                else -> Text(stringResource(R.string.pointify_expert_publish_error))
            }
        },
        confirmButton = {
            if (stage == RecipeReviewStage.READY && review != null && drawable != null) {
                TextButton(enabled = !busy, onClick = { publish(review) }) {
                    Text(stringResource(R.string.pointify_expert_publish_confirm))
                }
            } else if (stage == RecipeReviewStage.PENDING) {
                TextButton(enabled = !busy, onClick = refresh) {
                    Text(stringResource(R.string.expert_recipe_check))
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = close) { Text(stringResource(R.string.ui_done)) }
        }
    )
}

private fun decodeExpertRecipeReview(review: ExpertRecipeReview): Drawable? =
    decodeExpertCommunityMedia(review.bytes(), review.mime)

internal fun decodeExpertCommunityMedia(bytes: ByteArray, mime: String): Drawable? = runCatching {
    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) {
            decoder,
            info,
            _
        ->
        require(
            info.mimeType == mime && info.size.width == PUBLIC_CANDIDATE_EDGE &&
                info.size.height == PUBLIC_CANDIDATE_EDGE
        )
        decoder.setOnPartialImageListener { false }
    }
}.getOrNull()

@Composable
internal fun RecipeDrawable(drawable: Drawable, label: String, modifier: Modifier = Modifier) {
    DisposableEffect(drawable) {
        onDispose { (drawable as? AnimatedImageDrawable)?.stop() }
    }
    AndroidView(
        factory = { context ->
            ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        },
        modifier = modifier.size(128.dp),
        update = {
            it.contentDescription = label
            if (it.drawable !== drawable) {
                it.setImageDrawable(drawable)
                (drawable as? AnimatedImageDrawable)?.start()
            }
        }
    )
}
