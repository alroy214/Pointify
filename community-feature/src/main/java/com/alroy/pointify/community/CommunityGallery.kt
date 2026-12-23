package com.alroy.pointify.community

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun CommunityGallery(
    state: GalleryState,
    onSearchChange: (String) -> Unit,
    onCategoryChange: (CommunityCategory?) -> Unit,
    onDesignSelected: (GalleryDesign) -> Unit,
    modifier: Modifier = Modifier,
    onRetry: () -> Unit = {},
    preview: @Composable (GalleryDesign, Modifier) -> Unit = { _, _ -> },
    canLoadMore: Boolean = false,
    loadingMore: Boolean = false,
    onLoadMore: () -> Unit = {},
    footer: (@Composable () -> Unit)? = null,
    header: (@Composable () -> Unit)? = null,
    designActions: (@Composable (GalleryDesign) -> Unit)? = null,
    onPublishEmpty: (() -> Unit)? = null,
    vectorSection: Boolean = false,
    showCategories: Boolean = true,
) {
    val visible = filterGallery(state.designs, state.filter)
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap),
    ) {
        LazyVerticalGrid(
            modifier = Modifier.weight(1f),
            columns = GridCells.Adaptive(CommunityGalleryTileWidth),
            verticalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap),
            horizontalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap),
        ) {
            if (header != null) item(span = { GridItemSpan(maxLineSpan) }, key = "discover-header") { header() }
            if (vectorSection) item(span = { GridItemSpan(maxLineSpan) }, key = "editor-section-title") {
                Text(stringResource(R.string.community_motion_editor_section),
                    style = MaterialTheme.typography.titleMedium)
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "discover-filters") {
                GalleryFilters(state, onSearchChange, onCategoryChange, vectorSection, showCategories)
            }
            when (state.loadState) {
                GalleryLoadState.Loading -> items(4) { GalleryPlaceholder() }
                GalleryLoadState.Failed -> item(span = { GridItemSpan(maxLineSpan) }) {
                    CommunityStatusCard(
                        title = stringResource(if (vectorSection) R.string.community_motion_editor_failed
                            else R.string.community_load_failed),
                        message = stringResource(state.failure.messageResource()),
                        onRetry = onRetry,
                    )
                }
                GalleryLoadState.Ready -> {
                    if (state.refreshing && visible.isEmpty()) items(4) { GalleryPlaceholder() }
                    if (!state.refreshing && visible.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.extraLarge,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        ) {
                            val emptyCatalog = state.designs.isEmpty() && state.filter.category == null &&
                                state.filter.search.isBlank()
                            Column(
                                Modifier.fillMaxWidth().padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (emptyCatalog) Image(
                                    painterResource(R.drawable.ic_community_empty_designs),
                                    contentDescription = null,
                                    modifier = Modifier.size(72.dp),
                                )
                                Text(stringResource(when {
                                    emptyCatalog && vectorSection -> R.string.community_motion_editor_empty
                                    emptyCatalog -> R.string.community_catalog_empty
                                    else -> R.string.community_no_results
                                }), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(when {
                                    emptyCatalog && vectorSection -> R.string.community_motion_editor_empty_note
                                    emptyCatalog -> R.string.community_catalog_empty_message
                                    else -> R.string.community_empty_description
                                }), style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                if (emptyCatalog && onPublishEmpty != null) {
                                    FilledTonalButton(onClick = onPublishEmpty) {
                                        Text(stringResource(R.string.community_publish_title))
                                    }
                                }
                            }
                        }
                    }
                    items(visible, key = { it.id }) { design ->
                        CommunityDesignCard(design, { onDesignSelected(design) }, preview,
                            Modifier.animateItem(), enabled = !state.refreshing, actions = designActions)
                    }
                    if (canLoadMore) item(span = { GridItemSpan(maxLineSpan) }) {
                        FilledTonalButton(onClick = onLoadMore, enabled = !loadingMore,
                            modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.community_load_more))
                        }
                    }
                }
            }
            if (footer != null) item(span = { GridItemSpan(maxLineSpan) }, key = "community-footer") {
                Column(verticalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap)) { footer() }
            }
        }
    }
}

@Composable
internal fun GalleryPlaceholder() {
    Surface(
        Modifier.fillMaxWidth().height(164.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {}
}

@Composable
private fun GalleryFilters(
    state: GalleryState,
    onSearchChange: (String) -> Unit,
    onCategoryChange: (CommunityCategory?) -> Unit,
    vectorSection: Boolean,
    showCategories: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CommunityDiscoverySearchField(state.filter.search, onSearchChange, vectorSection)
        if (showCategories) Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = state.filter.category == null,
                onClick = { onCategoryChange(null) },
                label = { Text(stringResource(R.string.community_all)) },
            )
            CommunityCategory.entries.forEach { category ->
                FilterChip(
                    selected = state.filter.category == category,
                    onClick = { onCategoryChange(category) },
                    label = { Text(stringResource(category.labelResource())) },
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (state.refreshing || state.loadState == GalleryLoadState.Loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
fun CommunityDiscoverySearchField(
    query: String,
    onSearchChange: (String) -> Unit,
    vectorSection: Boolean = false,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onSearchChange,
        label = {
            Text(
                stringResource(
                    if (vectorSection) R.string.community_motion_editor_search else R.string.community_search_loaded,
                ),
            )
        },
        singleLine = true,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    )
}

val CommunityGalleryTileWidth = 174.dp
val CommunityGalleryTileGap = 12.dp

@Composable
private fun CommunityDesignCard(
    design: GalleryDesign,
    onClick: () -> Unit,
    preview: @Composable (GalleryDesign, Modifier) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    actions: (@Composable (GalleryDesign) -> Unit)? = null,
) {
    CommunityGalleryTile(
        title = communityDesignTitle(design),
        creator = communityCreatorDescription(design),
        onClick = onClick,
        preview = { preview(design, Modifier.fillMaxSize()) },
        modifier = modifier,
        enabled = enabled,
        details = if (design.expertMime != null) {
            {
                Text(
                    stringResource(R.string.community_catalog_expert),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        } else if (actions == null) {
            {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(design.category.labelResource()), modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(pluralStringResource(R.plurals.community_stars, design.rating, design.rating),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        } else null,
        actions = actions?.let { action -> { action(design) } },
    )
}

@Composable
fun CommunityGalleryTile(
    title: String,
    creator: String?,
    onClick: () -> Unit,
    preview: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    clickModifier: Modifier = Modifier,
    enabled: Boolean = true,
    details: (@Composable () -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    Card(
        modifier = modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().then(clickModifier).clickable(enabled = enabled, role = Role.Button, onClick = onClick)) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(8.dp).height(132.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
            ) {
                Box(contentAlignment = Alignment.Center) { preview() }
            }
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (creator != null) {
                    Text(creator, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                details?.invoke()
            }
        }
        if (actions != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) { actions() }
        }
    }
}

@Composable
internal fun CommunityStatusCard(
    title: String, message: String, onRetry: () -> Unit, retryEnabled: Boolean = true,
) {
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(CommunityGalleryTileGap)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(message, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(onClick = onRetry, enabled = retryEnabled) { Text(stringResource(R.string.community_retry)) }
        }
    }
}

private fun CommunityFailure?.messageResource(): Int = when (this) {
    CommunityFailure.ACCESS -> R.string.community_error_access
    CommunityFailure.CONNECTION -> R.string.community_error_connection
    CommunityFailure.CAPACITY -> R.string.community_error_capacity
    else -> R.string.community_action_failed
}

internal fun CommunityCategory.labelResource(): Int = when (this) {
    CommunityCategory.CLASSIC -> R.string.community_category_classic
    CommunityCategory.MINIMAL -> R.string.community_category_minimal
    CommunityCategory.DEX -> R.string.community_category_dex
    CommunityCategory.CREATIVE -> R.string.community_category_creative
    CommunityCategory.OTHER -> R.string.community_category_other
}
