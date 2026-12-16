package com.alroy.pointify.designer

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.alroy.pointify.R

@Composable
internal fun ExpertCommunityReviewButton(
    draft: ExpertRasterDraft,
    animated: Boolean,
    dismiss: () -> Unit
) {
    val recipe = draft.recipe ?: return
    val candidate = CommunityExpertRecipe(recipe, animated, draft, publishRequested = true)
    ExpertCommunityHandoff(candidate, dismiss)
}

@Composable
internal fun ExpertCommunityHandoff(candidate: CommunityExpertRecipe, dismiss: () -> Unit) {
    val stage = LocalStageCommunityExpertRecipe.current
    val open = LocalOpenCommunityForExpert.current
    if (candidate.animated || stage == null || open == null) return
    OutlinedButton(
        onClick = {
            stage(candidate)
            if (!candidate.publishRequested) {
                dismiss()
                open()
            }
        },
        modifier = Modifier.testTag("expert-community-png")
    ) {
        val label = if (candidate.publishRequested) {
            R.string.editor_share_to_community
        } else {
            R.string.expert_continue_to_community
        }
        Text(stringResource(label))
    }
}
