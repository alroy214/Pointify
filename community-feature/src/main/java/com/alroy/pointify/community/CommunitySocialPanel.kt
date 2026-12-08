package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
fun CommunitySocialPanel(
    state: DesignSocialState,
    ignoredCreators: Set<String>,
    commentDraft: String,
    onCommentDraftChange: (String) -> Unit,
    onSetStar: (Boolean) -> Unit,
    onSaveComment: (String) -> Unit,
    onDeleteOwnComment: () -> Unit,
    onReportComment: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val validDraft = validComment(commentDraft)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(pluralStringResource(R.plurals.community_stars, state.rating, state.rating))
        TextButton(onClick = { onSetStar(!state.starred) }, enabled = state.canStar) {
            Text(stringResource(if (state.starred) R.string.community_unstar else R.string.community_star))
        }
        Text(stringResource(R.string.community_comments), style = MaterialTheme.typography.titleMedium)
        visibleComments(state, ignoredCreators).forEach { comment ->
            Text(comment.authorName, style = MaterialTheme.typography.labelLarge)
            Text(comment.text)
            if (state.viewerId == comment.authorId) {
                TextButton(onClick = onDeleteOwnComment, enabled = state.canComment) {
                    Text(stringResource(R.string.community_delete_comment))
                }
            } else if (state.canComment) {
                TextButton(onClick = { onReportComment(comment.authorId) }) {
                    Text(stringResource(R.string.community_report_comment))
                }
            }
        }
        if (state.viewerId != null) {
            OutlinedTextField(
                value = commentDraft,
                onValueChange = onCommentDraftChange,
                label = { Text(stringResource(R.string.community_comment_hint)) },
                enabled = state.canComment,
                modifier = Modifier.fillMaxWidth(),
            )
            Row {
                Button(
                    onClick = { validDraft?.let(onSaveComment) },
                    enabled = state.canComment && validDraft != null,
                ) { Text(stringResource(R.string.community_save_comment)) }
            }
        }
    }
}

@Composable
fun CommunityCreatorProfile(
    profile: CreatorProfile,
    ignored: Boolean,
    canIgnore: Boolean,
    onSetIgnored: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(profile.displayName, style = MaterialTheme.typography.headlineSmall)
        if (profile.bio.isNotBlank()) Text(profile.bio)
        if (canIgnore) {
            TextButton(onClick = { onSetIgnored(!ignored) }) {
                Text(stringResource(if (ignored) R.string.community_unignore_creator else R.string.community_ignore_creator))
            }
        }
    }
}

@Composable
internal fun CommunityStarPanel(state: DesignSocialState, onSetStar: (Boolean) -> Unit) {
    Row {
        TextButton(onClick = { onSetStar(!state.starred) }, enabled = state.canStar) {
            Text("★ " + state.rating.toString())
        }
    }
}
