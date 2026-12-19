package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
) {
    val author = requireNotNull(state.creator)
    var selection by rememberSaveable(author.id) { mutableStateOf<String?>(null) }
    val item = state.creations.firstOrNull { it.id == selection }
    val back: () -> Unit = { if (selection != null) selection = null else controller.dismiss() }
    CommunityCreatorProfilePage(back = back) {
        if (item != null) {
            Text(communityDesignTitle(item), style = MaterialTheme.typography.headlineSmall)
            preview?.invoke(item, Modifier.fillMaxWidth().height(240.dp))
        } else {
            CommunityCreatorProfile(author, state.ignored, state.canIgnore,
                controller::setIgnored, preview = preview)
            CreatorDesignList(state, preview, { selection = it }, controller::loadCreations)
        }
    }
}

/** One profile surface for creator entry points; callers supply only verified public sections. */
@Composable
internal fun CommunityCreatorProfilePage(back: () -> Unit, content: @Composable () -> Unit) {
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
                        Text(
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
) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
