package com.alroy.pointify.designer

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class ReviewStage { AVAILABLE, BUSY, READY, FAILED }

@Composable
internal fun ExpertCommunityReviewButton(draft: ExpertRasterDraft, animated: Boolean) {
    val queue = LocalExpertRecipeQueue.current
    val action = expertReviewAction(queue, LocalExpertCommunityReview.current, draft, animated)
        ?: return
    val scope = rememberCoroutineScope()
    var stage by remember(draft, animated) { mutableStateOf(ReviewStage.AVAILABLE) }
    OutlinedButton(
        onClick = {
            stage = ReviewStage.BUSY
            scope.launch {
                stage = try {
                    action()
                    ReviewStage.READY
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    ReviewStage.FAILED
                }
            }
        },
        enabled = stage == ReviewStage.AVAILABLE || stage == ReviewStage.FAILED,
        modifier = Modifier.testTag(
            if (animated) "expert-community-gif" else "expert-community-png"
        )
    ) {
        Text(stringResource(expertReviewLabel(queue != null, animated)))
    }
    if (stage == ReviewStage.READY) {
        val message = if (queue == null) {
            R.string.expert_community_staged
        } else {
            R.string.expert_recipe_queued
        }
        Text(stringResource(message))
    }
    if (stage == ReviewStage.FAILED) Text(stringResource(R.string.designer_failed))
}

private fun expertReviewLabel(remote: Boolean, animated: Boolean): Int = when {
    remote && animated -> R.string.expert_recipe_send_gif
    remote -> R.string.expert_recipe_send_png
    animated -> R.string.expert_community_stage_gif
    else -> R.string.expert_community_stage_png
}

private fun expertReviewAction(
    queue: ExpertRecipeQueueAction?,
    shelf: ExpertCommunityShelf?,
    draft: ExpertRasterDraft,
    animated: Boolean
): (suspend () -> Unit)? = if (queue != null) {
    draft.recipe?.let { recipe -> { queue.submit(recipe, animated) } }
} else {
    shelf?.let { { it.stage(draft, animated) } }
}
