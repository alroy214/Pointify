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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
    showInlineBack: Boolean = true,
    detailFavorite: (@Composable (GalleryDesign) -> Unit)? = null,
    detailShare: (@Composable (GalleryDesign) -> Unit)? = null,
    motionCatalog: (@Composable (CommunityMotion) -> Unit)? = null,
    publicationMotion: CommunityMotion? = null,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val retainedGallery = rememberSaveableStateHolder()
    var savedMotion by rememberSaveable { mutableStateOf(publicationMotion.visibleTab()) }
    val showingMine = state.myShapesCreatorId != null
    val motion = if (showingMine) CommunityMotion.SHAPES else savedMotion.visibleTab()
    val catalogVisible = state.screen == CommunityScreen.GALLERY &&
        (motionCatalog == null || motion == CommunityMotion.SHAPES)
    DisposableEffect(controller, catalogVisible) {
        controller.setGalleryVisible(catalogVisible)
        onDispose { controller.setGalleryVisible(false) }
    }
    LaunchedEffect(showingMine) {
        if (showingMine) savedMotion = CommunityMotion.SHAPES
    }
    LaunchedEffect(controller, motion, motionCatalog != null) {
        if (motionCatalog == null || motion == CommunityMotion.SHAPES) controller.ensureLoaded()
    }
    LaunchedEffect(controller, publicationMotion, motionCatalog != null) {
        if (motionCatalog != null && controller.state.value.collection != CatalogCollection.DESIGNS) {
            controller.collection(CatalogCollection.DESIGNS)
        }
        if (publicationMotion != null) savedMotion = publicationMotion.visibleTab()
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    Column(Modifier.widthIn(max = 960.dp).fillMaxSize()) {
        if (state.screen == CommunityScreen.GALLERY && motionCatalog != null && !showingMine) {
            CommunityMotionTabs(motion) { savedMotion = it }
        }
        if (state.actionFailed && (state.screen != CommunityScreen.GALLERY ||
                motionCatalog == null || motion == CommunityMotion.SHAPES)) {
            Text(stringResource(R.string.community_action_failed))
        }
        when (state.screen) {
            CommunityScreen.GALLERY -> {
                if (motionCatalog != null && motion != CommunityMotion.SHAPES) {
                    Column(
                        Modifier.fillMaxSize().padding(vertical = 8.dp),
                    ) { motionCatalog(motion) }
                } else retainedGallery.SaveableStateProvider("community-discover-grid") {
                if (motionCatalog == null && controller.canBrowseExpert && !showingMine) {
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
                val vectorGallery = if (motionCatalog == null || showingMine) state.gallery else state.gallery.copy(
                    designs = state.gallery.designs.filter { !it.hasImage && it.expertMime == null },
                )
                CommunityGallery(vectorGallery, controller::search, controller::category,
                    { controller.select(it.id) }, Modifier.weight(1f), controller::refresh, preview,
                    state.canLoadMore, state.loadingMore, controller::loadMore, galleryFooter,
                    vectorSection = motionCatalog != null && !showingMine,
                    showCategories = !showingMine,
                    designActions = designActions.takeIf { state.collection == CatalogCollection.DESIGNS },
                    onPublishEmpty = if (allowPublish) controller::openPublish else null,
                    header = {
                        CommunityDiscoveryHeader(
                            state.order, controller::order, controller::refresh, controller::openPublish,
                            onMyDesigns, galleryFooter != null || !allowPublish,
                            showSort = state.collection == CatalogCollection.DESIGNS && !showingMine,
                            canRefresh = state.gallery.loadState == GalleryLoadState.Ready && !state.gallery.refreshing,
                        )
                        if (showingMine) {
                            FilterChip(
                                selected = true,
                                onClick = controller::clearMyPublishedShapes,
                                label = { Text(stringResource(R.string.community_my_shapes_clear_filter)) },
                                modifier = Modifier.testTag("community-my-shapes-filter"),
                            )
                        }
                    })
                }
            }
            CommunityScreen.DETAILS -> {
                val design = selectedDesign(state.gallery)
                val creatorAction = onViewCreator.takeIf {
                    state.collection == CatalogCollection.DESIGNS && design?.expertMime == null
                }
                val creator by produceState<CreatorProfile?>(null, controller, design?.id, creatorAction != null) {
                    value = null
                    if (design != null && creatorAction != null) value = controller.detailCreator(design)
                }
                CommunityDesignDetails(
                    state.gallery, controller::back, onReportDesign, preview,
                    onViewCreator = creatorAction,
                    creator = creator,
                    showInlineBack = showInlineBack,
                    hasRatingAction = state.social?.designId == design?.id && design != null,
                    allowReport = allowPublish && state.collection == CatalogCollection.DESIGNS && design?.expertMime == null,
                    socialContent = { design ->
                        if (state.social == null && state.actionFailed) {
                            TextButton(onClick = controller::retrySocial) { Text(stringResource(R.string.community_retry)) }
                        }
                        val favorite = if (state.collection == CatalogCollection.DESIGNS && design.expertMime == null) {
                            detailFavorite?.let { action ->
                                @Composable { action(design) }
                            }
                        } else {
                            null
                        }
                        val share: (@Composable () -> Unit)? =
                            if (state.collection == CatalogCollection.DESIGNS && design.expertMime == null) {
                                detailShare?.let { action -> @Composable { action(design) } }
                            } else {
                                null
                            }
                        val social = state.social?.takeIf { it.designId == design.id }
                        if (social != null) {
                            CommunityStarPanel(
                                social, controller::star, controller::react, favorite = favorite, share = share,
                            )
                        } else {
                            CommunityCursorActions(favorite, share) {}
                        }
                    })
            }
            CommunityScreen.PUBLISH -> {
                if (showInlineBack) TextButton(onClick = controller::back, enabled = !publishing) {
                    Text(stringResource(R.string.community_back))
                }
                CommunityPublishForm(state.publication, controller::publication, onChooseSource, onPublish,
                    submitting = publishing)
            }
        }
    }
    }
}

@Composable
fun CommunityDiscoveryHeader(
    order: CatalogOrder,
    onOrder: (CatalogOrder) -> Unit,
    onRefresh: () -> Unit,
    onPublish: () -> Unit,
    onMyDesigns: (() -> Unit)?,
    embedded: Boolean,
    showSort: Boolean,
    canRefresh: Boolean,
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
            OutlinedButton(onClick = { menuOpen = true }) {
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
        GalleryRefreshButton(onRefresh, enabled = canRefresh)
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

enum class CommunityMotion { SHAPES, IMAGES, ANIMATED }

// Animated is retained for compatibility with saved selections and legacy publication routes.
private fun CommunityMotion?.visibleTab(): CommunityMotion =
    if (this == CommunityMotion.IMAGES) CommunityMotion.IMAGES else CommunityMotion.SHAPES

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommunityMotionTabs(selected: CommunityMotion, onSelect: (CommunityMotion) -> Unit) {
    val tabs = listOf(
        CommunityMotion.SHAPES to R.string.community_motion_shapes,
        CommunityMotion.IMAGES to R.string.community_motion_images
    )
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        tabs.forEachIndexed { index, (motion, label) ->
            SegmentedButton(
                selected = selected == motion,
                onClick = { onSelect(motion) },
                shape = SegmentedButtonDefaults.itemShape(index, tabs.size),
                modifier = Modifier.testTag("community-motion-" + motion.name)
            ) {
                Text(stringResource(label))
            }
        }
    }
}
