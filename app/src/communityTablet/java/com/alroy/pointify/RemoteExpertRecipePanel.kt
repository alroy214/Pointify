package com.alroy.pointify

import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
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
import java.nio.ByteBuffer
import java.text.Normalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val PUBLIC_CANDIDATE_EDGE = 18

private enum class RecipeReviewStage { CLOSED, PENDING, READY, ERROR, DONE, HIDDEN, WITHDRAWN }

@Composable
internal fun RemoteExpertRecipePanel(
    client: ExpertRecipePublicationClient,
    submission: NativeExpertReceipt,
    onPublished: () -> Unit
) {
    val slot = submission.slot
    var stage by remember(client, submission) { mutableStateOf(RecipeReviewStage.CLOSED) }
    var review by remember(client, submission) { mutableStateOf<ExpertRecipeReview?>(null) }
    var busy by remember(client, submission) { mutableStateOf(false) }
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
    var pending by remember(client, submission) { mutableStateOf<ExpertRecipeJob?>(null) }
    var publication by remember(client, submission) { mutableStateOf<ExpertRecipeJob?>(null) }
    var refreshGeneration by remember(client, submission) { mutableStateOf(0) }
    suspend fun show(state: ExpertRecipeJob) {
        publication = state.takeIf { it.status in setOf("published", "hidden") }
        stage = when (state.status) {
            "ready_for_review" -> {
                review = client.review(state.id, slot.ownerUid)
                RecipeReviewStage.READY
            }
            "published" -> RecipeReviewStage.DONE
            "hidden" -> RecipeReviewStage.HIDDEN
            "withdrawn" -> RecipeReviewStage.WITHDRAWN
            "expired" -> RecipeReviewStage.ERROR
            else -> RecipeReviewStage.PENDING
        }
    }
    fun refresh() = action {
        review = null
        pending = null
        refreshGeneration++
        val before = client.state(slot.slot, slot.ownerUid)
        val pinned = submission.pin(before.id)
        val state = client.refreshReceipt(slot.slot, slot.ownerUid, pinned, before)
        show(state)
        if (stage == RecipeReviewStage.PENDING) pending = state
    }
    LaunchedEffect(client, submission, pending, refreshGeneration) {
        val original = pending ?: return@LaunchedEffect
        runExpertPanelAction(onError = { stage = RecipeReviewStage.ERROR }) {
            show(client.awaitReview(slot.slot, slot.ownerUid, original))
        }
    }
    TextButton(enabled = !busy, onClick = ::refresh) {
        Text(stringResource(R.string.expert_recipe_check))
    }
    if (stage != RecipeReviewStage.CLOSED) {
        RecipeReviewDialog(
            stage,
            review,
            busy,
            refresh = ::refresh,
            publish = { approved, publicTitle ->
                action {
                    client.confirm(approved, publicTitle)
                    onPublished()
                    stage = RecipeReviewStage.DONE
                    review = null
                }
            },
            changeVisibility = expertVisibilityAction(publication) { current ->
                action {
                    show(client.changePublicationVisibility(current, slot.ownerUid))
                    onPublished()
                }
            },
            close = {
                pending = null
                stage = RecipeReviewStage.CLOSED
                review = null
                publication = null
            }
        )
    }
}

private fun expertVisibilityAction(
    publication: ExpertRecipeJob?,
    change: (ExpertRecipeJob) -> Unit
): (() -> Unit)? = publication?.takeIf { it.canChangeVisibility }?.let { current ->
    { change(current) }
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
    publish: (ExpertRecipeReview, String?) -> Unit,
    changeVisibility: (() -> Unit)?,
    close: () -> Unit
) {
    val drawable = remember(review) { review?.let(::decodeExpertRecipeReview) }
    var title by remember(review) { mutableStateOf("") }
    val publicTitle = Normalizer.normalize(title.trim(), Normalizer.Form.NFC).ifEmpty { null }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.expert_recipe_check)) },
        text = {
            Column {
                RecipeReviewMessage(stage, drawable, busy)
                if (stage == RecipeReviewStage.READY && drawable != null) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { if (it.length <= 60) title = it },
                        enabled = !busy,
                        label = { Text(stringResource(R.string.expert_artwork_title_public)) },
                        singleLine = true
                    )
                }
            }
        },
        confirmButton = {
            if (stage == RecipeReviewStage.READY && review != null && drawable != null) {
                TextButton(enabled = !busy, onClick = { publish(review, publicTitle) }) {
                    Text(stringResource(R.string.pointify_expert_publish_confirm))
                }
            } else if (changeVisibility != null &&
                stage in setOf(RecipeReviewStage.DONE, RecipeReviewStage.HIDDEN)
            ) {
                TextButton(enabled = !busy, onClick = changeVisibility) {
                    val label = if (stage == RecipeReviewStage.HIDDEN) {
                        R.string.expert_recipe_community_restore
                    } else {
                        R.string.expert_recipe_community_hide
                    }
                    Text(stringResource(label))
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

@Composable
private fun RecipeReviewMessage(stage: RecipeReviewStage, drawable: Drawable?, busy: Boolean) {
    when {
        busy -> Text(stringResource(R.string.pointify_expert_publish_working))
        stage == RecipeReviewStage.PENDING -> Text(
            stringResource(R.string.expert_recipe_queued)
        )
        stage == RecipeReviewStage.DONE -> Text(
            stringResource(R.string.pointify_expert_publish_done)
        )
        stage == RecipeReviewStage.HIDDEN -> Text(
            stringResource(R.string.expert_recipe_community_hidden)
        )
        stage == RecipeReviewStage.WITHDRAWN -> Text(
            stringResource(R.string.expert_recipe_community_withdrawn)
        )
        stage == RecipeReviewStage.READY && drawable != null -> RecipeDrawable(
            drawable,
            stringResource(R.string.designer_candidate)
        )
        else -> Text(stringResource(R.string.pointify_expert_publish_error))
    }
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
        onDispose { (drawable as? Animatable)?.stop() }
    }
    AndroidView(
        factory = ::selectedRecipeImage,
        modifier = modifier.size(128.dp),
        update = { view ->
            view.contentDescription = label
            view.showRecipePreview(drawable)
        }
    )
}
