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
    ExpertCommunityHandoff(CommunityExpertRecipe(recipe, animated), dismiss)
}

@Composable
internal fun ExpertCommunityHandoff(candidate: CommunityExpertRecipe, dismiss: () -> Unit) {
    val stage = LocalStageCommunityExpertRecipe.current ?: return
    val open = LocalOpenCommunityForExpert.current ?: return
    OutlinedButton(
        onClick = {
            stage(candidate)
            dismiss()
            open()
        },
        modifier = Modifier.testTag(
            if (candidate.animated) "expert-community-gif" else "expert-community-png"
        )
    ) {
        Text(stringResource(R.string.expert_continue_to_community))
    }
}
