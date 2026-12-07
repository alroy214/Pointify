package com.alroy.pointify.community

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
) {
    val visible = filterGallery(state.designs, state.filter)
    Column(
        modifier = modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.community_gallery_title), style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            value = state.filter.search,
            onValueChange = onSearchChange,
            label = { Text(stringResource(R.string.community_search_loaded)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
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
        if (state.loadState == GalleryLoadState.Loading) {
            CircularProgressIndicator()
        } else if (state.loadState == GalleryLoadState.Failed) {
            Text(stringResource(R.string.community_load_failed))
            TextButton(onClick = onRetry) { Text(stringResource(R.string.community_retry)) }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (visible.isEmpty()) item { Text(stringResource(R.string.community_no_results)) }
                items(visible, key = { it.id }) { design ->
                    Card(
                        onClick = { onDesignSelected(design) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(Modifier.size(56.dp)) {
                                    preview(design, Modifier.fillMaxSize())
                                }
                                Text(design.title, style = MaterialTheme.typography.titleMedium)
                            }
                            Text(stringResource(R.string.community_by_creator, design.creatorName))
                            Text(stringResource(design.category.labelResource()))
                            Text(pluralStringResource(R.plurals.community_stars, design.rating, design.rating))
                            if (design.description.isNotBlank()) Text(design.description)
                        }
                    }
                }
                if (canLoadMore) item {
                    TextButton(onClick = onLoadMore, enabled = !loadingMore) {
                        Text(stringResource(if (loadingMore) R.string.community_loading_more else R.string.community_load_more))
                    }
                }
            }
        }
    }
}

internal fun CommunityCategory.labelResource(): Int = when (this) {
    CommunityCategory.CLASSIC -> R.string.community_category_classic
    CommunityCategory.MINIMAL -> R.string.community_category_minimal
    CommunityCategory.DEX -> R.string.community_category_dex
    CommunityCategory.CREATIVE -> R.string.community_category_creative
    CommunityCategory.OTHER -> R.string.community_category_other
}
