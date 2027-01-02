package com.alroy.pointify.community

private data class CombinedOwnerCursor(
    val query: CatalogQuery,
    val regular: CatalogCursor?,
    val expert: CatalogCursor?,
) : CatalogCursor

/** Both owner sources or an error; never present a partial Regular-only "My Designs" list. */
internal suspend fun CommunityCatalogRepository.loadOwnDiscover(
    query: CatalogQuery,
    cursor: CatalogCursor?,
): CatalogPage {
    if (query.creatorId == null) return loadPage(query, cursor)
    check(supportsOwnerExpertCatalog)
    val owner = query.creatorId
    val previous = cursor?.let { (it as CombinedOwnerCursor).also { prior -> require(prior.query == query) } }
    val regular = if (previous == null || previous.regular != null) loadPage(query, previous?.regular) else null
    val expert = if (previous == null || previous.expert != null) loadOwnerExpertPage(owner, previous?.expert) else null
    val regularItems = regular?.designs.orEmpty().filter { !it.hasImage && it.expertMime == null }
    val expertItems = expert?.designs.orEmpty()
    require(regular?.designs.orEmpty().all { it.creatorId == owner })
    require(expertItems.all { it.creatorId == owner && !it.hasImage && it.expertMime != null })
    val items = regularItems + expertItems
    require(items.distinctBy { it.id }.size == items.size)
    val next = if (regular?.next != null || expert?.next != null) {
        CombinedOwnerCursor(query, regular?.next, expert?.next)
    } else null
    return CatalogPage(items, next)
}

/** Re-read exactly the previously loaded page count using the new snapshot's cursors. */
internal data class ReloadedDiscoverPages(
    val firstPage: List<GalleryDesign>,
    val designs: List<GalleryDesign>,
    val next: CatalogCursor?,
    val pages: Int,
)

internal suspend fun CommunityCatalogRepository.loadDiscoverPages(
    query: CatalogQuery,
    count: Int,
): ReloadedDiscoverPages {
    require(count > 0)
    val first = loadOwnDiscover(query, null)
    var next = first.next
    var designs = first.designs
    var pages = 1
    while (pages < count && next != null) {
        val page = loadOwnDiscover(query, next)
        designs = mergeCatalog(designs, page.designs)
        next = page.next
        pages++
    }
    return ReloadedDiscoverPages(first.designs, designs, next, pages)
}
