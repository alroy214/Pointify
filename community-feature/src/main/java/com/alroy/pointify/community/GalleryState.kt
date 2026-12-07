package com.alroy.pointify.community

enum class CommunityCategory { CLASSIC, MINIMAL, DEX, CREATIVE, OTHER }

data class GalleryDesign(
    val id: String,
    val creatorId: String,
    val creatorName: String,
    val title: String,
    val description: String,
    val category: CommunityCategory,
    val rating: Int,
) {
    init {
        require(id.isNotBlank() && creatorId.isNotBlank())
        require(title.isNotBlank() && rating >= 0)
    }
}

data class GalleryFilter(
    val search: String = "",
    val category: CommunityCategory? = null,
    val ignoredCreators: Set<String> = emptySet(),
)

data class GalleryState(
    val filter: GalleryFilter = GalleryFilter(),
    val designs: List<GalleryDesign> = emptyList(),
)

interface CommunityGalleryRepository {
    suspend fun loadGallery(): List<GalleryDesign>
}

// This filters an already loaded bounded page, not the entire online catalog.
fun filterGallery(
    designs: List<GalleryDesign>,
    filter: GalleryFilter,
): List<GalleryDesign> {
    val query = filter.search.trim()
    return designs.filter { design ->
        design.creatorId !in filter.ignoredCreators &&
            (filter.category == null || design.category == filter.category) &&
            (query.isEmpty() ||
                design.title.contains(query, ignoreCase = true) ||
                design.description.contains(query, ignoreCase = true) ||
                design.creatorName.contains(query, ignoreCase = true))
    }
}
