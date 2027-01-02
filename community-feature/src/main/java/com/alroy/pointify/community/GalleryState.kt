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
    val pointer: CommunityPointer? = null,
    val hasImage: Boolean = false,
    val expertMime: String? = null,
    val nativeExpertDigest: String? = null,
) {
    init {
        require(id.isNotBlank() && creatorId.isNotBlank())
        require(title.isNotBlank() && rating >= 0)
        require(nativeExpertDigest == null || (expertMime != null && nativePublicationHash.matches(id) &&
            nativePublicationHash.matches(nativeExpertDigest)))
        require(expertMime == null || (!hasImage && expertMime in setOf("image/png", "image/gif")))
    }
}

private val nativePublicationHash = Regex("[0-9a-f]{64}")

data class GalleryFilter(
    val search: String = "",
    val category: CommunityCategory? = null,
    val ignoredCreators: Set<String> = emptySet(),
)

data class GalleryState(
    val filter: GalleryFilter = GalleryFilter(),
    val designs: List<GalleryDesign> = emptyList(),
    val selectedDesignId: String? = null,
    val loadState: GalleryLoadState = GalleryLoadState.Ready,
    val failure: CommunityFailure? = null,
    val refreshing: Boolean = false,
)

enum class GalleryLoadState { Loading, Ready, Failed }

// Resolve by stable identity from the current snapshot, never a stale UI object.
// Ignoring a creator also closes any previously opened details.
fun selectedDesign(state: GalleryState): GalleryDesign? =
    state.designs.firstOrNull {
        it.id == state.selectedDesignId && it.creatorId !in state.filter.ignoredCreators
    }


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
