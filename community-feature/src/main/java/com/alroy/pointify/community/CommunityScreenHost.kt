package com.alroy.pointify.community

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Isolated navigation host; the studio supplies preview and explicit publish/report actions. */
@Composable
fun CommunityScreenHost(
    controller: CommunityViewModel,
    onChooseSource: () -> Unit,
    onPublish: (PublicationRequest) -> Unit,
    onOpenLocalPreview: (String) -> Unit,
    onReportDesign: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onReportComment: (String, String) -> Unit = { _, _ -> },
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    publishing: Boolean = false,
    onViewCreator: ((String) -> Unit)? = null,
    onMyDesigns: (() -> Unit)? = null,
    galleryFooter: (@Composable () -> Unit)? = null,
    allowPublish: Boolean = true,
    designActions: (@Composable (GalleryDesign) -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    LaunchedEffect(controller) { controller.ensureLoaded() }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 960.dp).fillMaxSize()) {
        if (state.actionFailed) Text(stringResource(R.string.community_action_failed))
        when (state.screen) {
            CommunityScreen.GALLERY -> {
                if (controller.canBrowseExpert) {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.collection == CatalogCollection.DESIGNS,
                            onClick = { controller.collection(CatalogCollection.DESIGNS) },
                            label = { Text(stringResource(R.string.community_catalog_designs)) },
                        )
                        FilterChip(
                            selected = state.collection == CatalogCollection.EXPERT,
                            onClick = { controller.collection(CatalogCollection.EXPERT) },
                            label = { Text(stringResource(R.string.community_catalog_expert)) },
                        )
                    }
                }
                CommunityGallery(state.gallery, controller::search, controller::category,
                    { controller.select(it.id) }, Modifier.weight(1f), controller::refresh, preview,
                    state.canLoadMore, state.loadingMore, controller::loadMore, galleryFooter,
                    designActions = designActions.takeIf { state.collection == CatalogCollection.DESIGNS },
                    onPublishEmpty = if (allowPublish) controller::openPublish else null,
                    header = {
                        if (state.gallery.loadState == GalleryLoadState.Ready) {
                            GalleryActions(state.order, controller::order, controller::refresh,
                                controller::openPublish, onMyDesigns, galleryFooter != null || !allowPublish,
                                showSort = state.collection == CatalogCollection.DESIGNS,
                                refreshing = state.gallery.refreshing)
                        } else {
                            Text(stringResource(R.string.community_discover),
                                style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
                        }
                    })
            }
            CommunityScreen.DETAILS -> CommunityDesignDetails(
                state.gallery, controller::back, onOpenLocalPreview, onReportDesign, preview,
                onViewCreator = onViewCreator,
                allowReport = allowPublish && state.collection == CatalogCollection.DESIGNS,
                socialContent = { design ->
                    if (state.social == null && state.actionFailed) {
                        TextButton(onClick = controller::retrySocial) { Text(stringResource(R.string.community_retry)) }
                    }
                    state.social?.takeIf { it.designId == design.id }?.let { social ->
                        CommunityStarPanel(social, controller::star, controller::react)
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
}

@Composable
private fun GalleryActions(
    order: CatalogOrder,
    onOrder: (CatalogOrder) -> Unit,
    onRefresh: () -> Unit,
    onPublish: () -> Unit,
    onMyDesigns: (() -> Unit)?,
    embedded: Boolean,
    showSort: Boolean,
    refreshing: Boolean,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (embedded) {
            Text(
                stringResource(R.string.community_discover),
                Modifier.weight(1f),
                style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Button(onClick = onPublish, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.community_publish_title))
            }
        }
        if (onMyDesigns != null) FilledTonalButton(onClick = onMyDesigns) {
            Text(stringResource(R.string.community_my_designs))
        }
        if (showSort) Box {
            OutlinedButton(onClick = { menuOpen = true }, enabled = !refreshing) {
                Icon(
                    painterResource(R.drawable.ic_community_sort),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.community_sort), maxLines = 1)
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
            }
        }
        GalleryRefreshButton(onRefresh, enabled = !refreshing)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryRefreshButton(onRefresh: () -> Unit, enabled: Boolean) {
    val label = stringResource(R.string.community_refresh_designs)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        focusable = false,
    ) {
        IconButton(onClick = onRefresh, enabled = enabled) {
            Icon(painterResource(R.drawable.ic_community_refresh), contentDescription = label)
        }
    }
}
