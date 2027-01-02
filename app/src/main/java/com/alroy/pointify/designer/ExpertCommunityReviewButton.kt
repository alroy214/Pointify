package com.alroy.pointify.designer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alroy.pointify.R

@Composable
internal fun ExpertCommunityReviewButton(
    draft: ExpertRasterDraft,
    animated: Boolean,
    dismiss: () -> Unit,
    publication: ExpertDraftPublicationUi? = null
) {
    val recipe = draft.recipe ?: return
    val candidate = CommunityExpertRecipe(recipe, animated, draft, publishRequested = true)
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ExpertCommunityHandoff(candidate, dismiss, publication)
        publication?.let { ExpertPublicationIndicator(it) }
    }
}

@Composable
internal fun ExpertCommunityHandoff(
    candidate: CommunityExpertRecipe,
    dismiss: () -> Unit,
    publication: ExpertDraftPublicationUi? = null
) {
    val stage = LocalStageCommunityExpertRecipe.current
    val open = LocalOpenCommunityForExpert.current
    if (candidate.animated || stage == null || open == null) return
    OutlinedButton(
        onClick = {
            val retry = publication?.retry
            if (retry != null) {
                retry()
            } else {
                stage(candidate)
                if (!candidate.publishRequested) {
                    dismiss()
                    open()
                }
            }
        },
        enabled = publication == null || publication.canRetry,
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

@Composable
private fun ExpertPublicationIndicator(publication: ExpertDraftPublicationUi) {
    val label = stringResource(publication.label)
    val colors = MaterialTheme.colorScheme
    val statusColor = if (publication.published) {
        colors.onPrimaryContainer
    } else {
        colors.onSurfaceVariant
    }
    Surface(
        modifier = Modifier.testTag("expert-publication-feedback").semantics {
            contentDescription = label
        },
        shape = CircleShape,
        color = if (publication.published) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = statusColor
    ) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            if (publication.working) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    painterResource(R.drawable.ic_action_nav_community),
                    contentDescription = null,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
    }
}
