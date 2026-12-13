package com.alroy.pointify.community

// Explicitly injected local data; no automatic fallback from a real service.
class InMemoryGalleryRepository(
    designs: List<GalleryDesign>,
    ignoredCreators: Set<String> = emptySet(),
) : CommunityCatalogRepository {
    private val snapshot = designs.toList()
    private val ignored = ignoredCreators.toSet()
    private data class Cursor(val owner: InMemoryGalleryRepository, val query: CatalogQuery, val offset: Int) : CatalogCursor

    override suspend fun loadIgnoredCreators(): Set<String> = ignored.toSet()

    override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
        val offset = if (cursor == null) 0 else {
            require(cursor is Cursor && cursor.owner === this && cursor.query == query)
            cursor.offset
        }
        val filtered = snapshot.filter {
            (query.category == null || it.category == query.category) &&
                (query.creatorId == null || query.creatorId == it.creatorId)
        }
        val ordered = if (query.order == CatalogOrder.POPULAR) filtered.sortedByDescending { it.rating } else filtered
        val page = ordered.drop(offset).take(20)
        val next = offset + page.size
        return CatalogPage(page, if (next < ordered.size) Cursor(this, query, next) else null)
    }
}
