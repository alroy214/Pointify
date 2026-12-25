package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Public creations only. This route never replaces the caller's selected detail or gallery filter. */
@Composable
internal fun CommunityCreatorCreations(
    state: CommunityModerationUi,
    controller: CommunityModerationController,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
    detailFavorite: (@Composable (GalleryDesign) -> Unit)? = null,
    detailShare: (@Composable (GalleryDesign) -> Unit)? = null,
) {
    val author = requireNotNull(state.creator)
    val list = rememberLazyListState()
    val item = state.creations.singleOrNull { it.id == state.selectedCreationId && it.creatorId == author.id }
    val back: () -> Unit = { if (state.selectedCreationId != null) controller.closeCreation() else controller.dismiss() }
    CommunityCreatorProfilePage(back = back, showTitle = item == null) {
        if (item != null) {
            val social = state.creationSocial?.takeIf { it.designId == item.id }
            CommunityDesignDetails(
                GalleryState(designs = listOf(item), selectedDesignId = item.id),
                onBack = controller::closeCreation,
                onReport = { controller.chooseReport(ReportTarget(it)) },
                preview = { design, modifier -> preview?.invoke(design, modifier) },
                onViewCreator = { controller.closeCreation() },
                creator = author,
                allowReport = state.canIgnore,
                hasRatingAction = social != null,
                showInlineBack = false,
                socialContent = { design ->
                    if (state.creationActionFailed) TextButton(onClick = controller::retryCreationSocial) {
                        Text(stringResource(R.string.community_retry))
                    }
                    val favorite = detailFavorite?.let { action -> @Composable { action(design) } }
                    val share = detailShare?.let { action -> @Composable { action(design) } }
                    if (social != null) {
                        CommunityStarPanel(social, controller::starCreation, controller::reactCreation,
                            favorite = favorite, share = share)
                    } else {
                        CommunityCursorActions(favorite, share) {}
                    }
                },
            )
        } else {
            CommunityCreatorProfile(author, state.ignored, state.canIgnore,
                controller::setIgnored, preview = preview)
            CreatorDesignList(state, preview, controller::selectCreation, controller::loadCreations, list)
        }
    }
}

/** One profile surface for creator entry points; callers supply only verified public sections. */
@Composable
internal fun CommunityCreatorProfilePage(
    back: () -> Unit,
    showTitle: Boolean = true,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize().testTag("community-creator-creations")) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 720.dp).fillMaxSize().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = back, modifier = Modifier.testTag("community-creator-back")) {
                            Icon(
                                painterResource(R.drawable.ic_community_creator_back),
                                contentDescription = stringResource(R.string.community_creator_back)
                            )
                        }
                        if (showTitle) Text(
                            stringResource(R.string.community_creator_public_designs),
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    content()
                }
            }
        }
    }
}

@Composable
private fun CreatorDesignList(
    state: CommunityModerationUi,
    preview: (@Composable (GalleryDesign, Modifier) -> Unit)?,
    onSelect: (String) -> Unit,
    onLoadMore: () -> Unit,
    list: LazyListState,
) {
    LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.creations, key = { it.id }) { design ->
            Card(onClick = { onSelect(design.id) }, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    preview?.invoke(design, Modifier.size(48.dp))
                    Text(communityDesignTitle(design), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        item {
            when {
                state.loadingCreations -> CircularProgressIndicator()
                state.creationsFailed -> {
                    Text(stringResource(R.string.community_creator_load_failed))
                    TextButton(onClick = onLoadMore) { Text(stringResource(R.string.community_retry)) }
                }
                state.canLoadCreations -> TextButton(onClick = onLoadMore) {
                    Text(stringResource(R.string.community_load_more))
                }
                state.creations.isEmpty() -> Text(stringResource(R.string.community_creator_no_designs))
            }
        }
    }
}
