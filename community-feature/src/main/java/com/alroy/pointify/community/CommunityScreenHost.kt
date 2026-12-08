package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Isolated navigation host; the studio supplies preview and explicit publish/report actions. */
@Composable
fun CommunityScreenHost(
    controller: CommunityViewModel,
    onChooseSource: () -> Unit,
    onPublish: (PublicationRequest) -> Unit,
    onOpenLocalPreview: (String) -> Unit,
    onReportDesign: (String) -> Unit,
    onReportComment: (String, String) -> Unit,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    publishing: Boolean = false,
    onViewCreator: ((String) -> Unit)? = null,
    onMyDesigns: (() -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    LaunchedEffect(controller) { controller.ensureLoaded() }
    var comment by remember(controller, state.gallery.selectedDesignId) { mutableStateOf("") }
    Column(modifier.fillMaxSize()) {
        if (state.actionFailed) Text(stringResource(R.string.community_action_failed))
        when (state.screen) {
            CommunityScreen.GALLERY -> {
                if (state.gallery.loadState == GalleryLoadState.Ready) {
                    GalleryActions(state.order, controller::order, controller::refresh,
                        controller::openPublish, onMyDesigns)
                }
                CommunityGallery(state.gallery, controller::search, controller::category,
                    { controller.select(it.id) }, Modifier.weight(1f), controller::refresh, preview,
                    state.canLoadMore, state.loadingMore, controller::loadMore)
            }
            CommunityScreen.DETAILS -> CommunityDesignDetails(
                state.gallery, controller::back, onOpenLocalPreview, onReportDesign, preview,
                onViewCreator = onViewCreator,
                socialContent = { design ->
                    if (state.social == null && state.actionFailed) {
                        TextButton(onClick = controller::retrySocial) { Text(stringResource(R.string.community_retry)) }
                    }
                    state.social?.takeIf { it.designId == design.id }?.let { social ->
                        CommunitySocialPanel(social, state.gallery.filter.ignoredCreators, comment, { comment = it },
                            { controller.star(it) }, { controller.comment(it) }, { controller.deleteComment() },
                            { onReportComment(design.id, it) })
                    }
                })
            CommunityScreen.PUBLISH -> {
                TextButton(onClick = controller::back, enabled = !publishing) { Text(stringResource(R.string.community_back)) }
                CommunityPublishForm(state.publication, controller::publication, onChooseSource, onPublish,
                    submitting = publishing)
            }
        }
    }
}

@Composable
private fun GalleryActions(
    order: CatalogOrder,
    onOrder: (CatalogOrder) -> Unit,
    onRefresh: () -> Unit,
    onPublish: () -> Unit,
    onMyDesigns: (() -> Unit)?,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = onPublish, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.community_publish_title))
        }
        if (onMyDesigns != null) FilledTonalButton(onClick = onMyDesigns) {
            Text(stringResource(R.string.community_my_designs))
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(painterResource(R.drawable.ic_community_sort),
                    contentDescription = stringResource(R.string.community_sort))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                CatalogOrder.entries.forEach { item ->
                    DropdownMenuItem(
                        text = { Text(stringResource(if (item == CatalogOrder.NEWEST)
                            R.string.community_newest else R.string.community_popular)) },
                        onClick = { menuOpen = false; onOrder(item) },
                        trailingIcon = if (item == order) {
                            { Icon(painterResource(R.drawable.ic_community_check), contentDescription = null) }
                        } else null,
                    )
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.community_refresh)) },
                    onClick = { menuOpen = false; onRefresh() })
            }
        }
    }
}
