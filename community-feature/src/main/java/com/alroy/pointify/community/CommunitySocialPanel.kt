package com.alroy.pointify.community

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Legacy entry point, intentionally no comment input or comment display. */
@Suppress("UNUSED_PARAMETER")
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
    CommunityStarPanel(state, onSetStar, modifier = modifier)
}

@Composable
fun CommunityCreatorProfile(
    profile: CreatorProfile,
    ignored: Boolean,
    canIgnore: Boolean,
    onSetIgnored: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)? = null,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (preview != null) CommunityAvatarIcon(profile.avatar, preview, Modifier.size(64.dp))
            Column(Modifier.weight(1f)) {
                val name = publicCreatorDescription(profile.displayName).ifBlank {
                    publicCreatorDescription(profile.handle)
                }
                Text(
                    name.ifBlank { stringResource(R.string.community_creator_unknown) },
                    style = MaterialTheme.typography.headlineSmall
                )
            }
        }
        if (canIgnore) {
            TextButton(onClick = { onSetIgnored(!ignored) }) {
                Text(stringResource(if (ignored) R.string.community_unignore_creator else R.string.community_ignore_creator))
            }
        }
    }
}

@Composable
internal fun CommunityStarPanel(
    state: DesignSocialState,
    onSetStar: (Boolean) -> Unit,
    onReact: (String?) -> Unit = {},
    modifier: Modifier = Modifier,
    favorite: (@Composable () -> Unit)? = null,
    share: (@Composable () -> Unit)? = null,
) {
    var picker by remember(state.designId) { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CommunityCursorActions(favorite = favorite, share = share) {
            val action = stringResource(if (state.starred) R.string.community_unstar else R.string.community_star)
            val total = pluralStringResource(R.plurals.community_stars, state.rating, state.rating)
            TextButton(
                onClick = { onSetStar(!state.starred) },
                enabled = state.canStar,
                modifier = Modifier.semantics { contentDescription = "$action, $total" },
            ) {
                Text(if (state.starred) "🌟" else "☆")
                Text("  " + state.rating)
            }
        }
        if (state.reactionsAvailable) {
            TextButton(
                onClick = { picker = true }, enabled = state.canReact,
            ) {
                Text(state.reaction ?: stringResource(R.string.community_emoji_reaction))
            }
        }
        if (state.reactionCounts.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                state.reactionCounts.entries.sortedByDescending { it.value }.take(6).forEach { (emoji, count) ->
                    TextButton(onClick = { onReact(if (state.reaction == emoji) null else emoji) },
                        enabled = state.canReact) { Text("$emoji $count") }
                }
            }
        }
    }
    if (picker) ReactionPicker(state.reaction, { emoji -> picker = false; onReact(emoji) }, { picker = false })
}

/** Logical reading order, with no nested card clicks or directional hard-coding. */
@Composable
fun CommunityCursorActions(
    favorite: (@Composable () -> Unit)?,
    share: (@Composable () -> Unit)?,
    star: (@Composable () -> Unit)?,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        if (favorite != null) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { favorite() }
        }
        if (star != null) {
            if (favorite != null || share != null) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { star() }
            } else {
                star()
            }
        }
        if (share != null) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { share() }
        }
    }
}

@Composable
private fun ReactionPicker(selected: String?, onChoose: (String?) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.community_emoji_reaction)) },
        text = {
            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                modifier = Modifier.heightIn(max = 360.dp),
            ) {
                items(communityReactions, key = { it }) { emoji ->
                    TextButton(onClick = { onChoose(emoji) }) {
                        Text(emoji, style = MaterialTheme.typography.titleLarge,
                            color = if (selected == emoji) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        },
        confirmButton = {
            if (selected != null) TextButton(onClick = { onChoose(null) }) {
                Text(stringResource(R.string.community_remove_reaction))
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.community_cancel)) } },
    )
}
