package com.alroy.pointify.community

// Explicitly injected local data; no automatic fallback from a real service.
class InMemoryGalleryRepository(
    designs: List<GalleryDesign>,
) : CommunityGalleryRepository {
    private val snapshot = designs.toList()

    override suspend fun loadGallery(): List<GalleryDesign> = snapshot.toList()
}
