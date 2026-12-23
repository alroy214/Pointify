package com.alroy.pointify

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.alroy.pointify.community.CatalogOrder
import com.alroy.pointify.community.CommunityDiscoveryHeader
import com.alroy.pointify.community.CommunityDiscoverySearchField
import com.alroy.pointify.community.CommunityMotion
import com.alroy.pointify.community.firebase.ExpertGuestRecipe

@Composable
internal fun ExpertDiscoveryCatalogHeader(
    motion: CommunityMotion,
    ready: Boolean,
    paged: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    favorites: ExpertImageFavoritesUi,
    canRefresh: Boolean,
    onRefresh: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (motion == CommunityMotion.IMAGES) {
            CommunityDiscoveryHeader(
                order = CatalogOrder.NEWEST,
                onOrder = {},
                onRefresh = onRefresh,
                onPublish = {},
                onMyDesigns = null,
                embedded = true,
                showSort = false,
                canRefresh = canRefresh
            )
        }
        ExpertGalleryHeader(ready, paged)
        if (motion == CommunityMotion.IMAGES) {
            CommunityDiscoverySearchField(query, onQueryChange)
            ExpertImageFavoritesShelf(favorites)
        }
    }
}

internal fun refreshExpertCatalog(feed: ExpertGuestFeed, images: ExpertImagePager?, revision: Int) {
    if (images != null) {
        images.refresh(revision, force = true)
    } else {
        feed.load(revision, force = true)
    }
}

internal fun LazyGridScope.expertSearchResults(
    records: List<ExpertGuestRecipe>,
    search: ExpertLoadedSearch,
    retry: @Composable () -> Unit
): List<ExpertGuestRecipe>? {
    val matches = search.match(records)
    if (matches == null) {
        item(span = { GridItemSpan(maxLineSpan) }) { CircularProgressIndicator() }
    } else if (search.active && matches.isEmpty() && !search.incomplete) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(stringResource(com.alroy.pointify.community.R.string.community_no_results))
        }
    }
    if (search.incomplete) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text(stringResource(R.string.expert_v2_media_unavailable))
                retry()
            }
        }
    }
    return matches?.takeUnless { search.active && it.isEmpty() }
}

/** Search only entries already loaded by the current gallery source, never a wider query. */
internal data class ExpertSearchName(
    val title: String?,
    val creator: String?,
    val incomplete: Boolean = false
) {
    fun matches(query: String): Boolean {
        return title?.contains(query, ignoreCase = true) == true ||
            creator?.contains(query, ignoreCase = true) == true
    }
}

internal class ExpertLoadedSearch(
    private val query: String,
    private val index: Map<ExpertGuestRecipe, ExpertSearchName>?
) {
    val active = query.isNotBlank()
    val incomplete = active && index?.values?.any { it.incomplete } == true

    fun match(records: List<ExpertGuestRecipe>): List<ExpertGuestRecipe>? {
        if (!active) return records
        return index?.let { names -> records.filter { names[it]?.matches(query.trim()) == true } }
    }
}

@Composable
internal fun rememberExpertLoadedSearch(
    thumbnails: ExpertGuestThumbnails?,
    recent: Result<List<ExpertGuestRecipe>>?,
    invalidAnimations: Set<String>,
    query: String
): ExpertLoadedSearch {
    val records = recent?.getOrNull().orEmpty().filter {
        it.mime == "image/png" && it.id !in invalidAnimations
    }
    val active = query.isNotBlank()
    val cache = remember(thumbnails) { mutableMapOf<ExpertGuestRecipe, ExpertSearchName>() }
    var index by remember(thumbnails, records, active) {
        mutableStateOf<Map<ExpertGuestRecipe, ExpertSearchName>?>(null)
    }
    LaunchedEffect(thumbnails, records, active) {
        if (active && thumbnails != null) {
            index = records.associateWith { record ->
                cache[record] ?: searchExpertName(record, thumbnails).also { name ->
                    if (!name.incomplete) cache[record] = name
                }
            }
        }
    }
    return ExpertLoadedSearch(query, index)
}

private suspend fun searchExpertName(
    record: ExpertGuestRecipe,
    thumbnails: ExpertGuestThumbnails
): ExpertSearchName {
    // Explicit search may verify a loaded off-screen entry; no background prefetch.
    if (guestRead { thumbnails.load(record) }.isFailure) {
        return ExpertSearchName(null, null, incomplete = true)
    }
    val credit = guestRead { thumbnails.credit(record) }
    val title = verifiedExpertPngTitle(
        record.mime,
        record.digest,
        true,
        credit.getOrNull()?.title ?: record.publicTitle
    )
    return ExpertSearchName(title, credit.getOrNull()?.creator, incomplete = credit.isFailure)
}
