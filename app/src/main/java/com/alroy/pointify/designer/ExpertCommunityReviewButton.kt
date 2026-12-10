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
    val shelf = LocalExpertCommunityReview.current ?: return
    val scope = rememberCoroutineScope()
    var stage by remember(draft, animated) { mutableStateOf(ReviewStage.AVAILABLE) }
    OutlinedButton(
        onClick = {
            stage = ReviewStage.BUSY
            scope.launch {
                stage = try {
                    shelf.stage(draft, animated)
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
        Text(
            stringResource(
                if (animated) {
                    R.string.expert_community_stage_gif
                } else {
                    R.string.expert_community_stage_png
                }
            )
        )
    }
    if (stage == ReviewStage.READY) Text(stringResource(R.string.expert_community_staged))
    if (stage == ReviewStage.FAILED) Text(stringResource(R.string.designer_failed))
}
