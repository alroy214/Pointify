package com.alroy.pointify.community

data class CommunityPointer(
    val shape: String, val fill: Int, val outline: Int, val size: Double,
    val stroke: Double, val opacity: Double, val x: Double, val y: Double,
) {
    init {
        require(shape in setOf("Arrow","ClassicArrow","SlimArrow","LinkHand","TextBeam","Dot","Diamond","Ring","Cross","Triangle","ModernDex"))
        require(fill in -16777216..-1 && outline in -16777216..-1)
        require(size in 16.0..64.0 && stroke in 0.0..4.0 && opacity in 0.1..1.0)
        require(x in 0.0..0.9900000095367432 && y in 0.0..0.9900000095367432)
    }
}

/** Transport only; the studio must decode/normalize and validate image contents before preview or export. */
class CommunityDesignPayload(
    val pointer: CommunityPointer,
    image: ByteArray?,
    val expertMedia: CommunityExpertMedia? = null
) {
    private val imageBytes = image?.copyOf()
    init { require(imageBytes == null || imageBytes.size in 1..51200) }
    init {
        require(expertMedia == null || (imageBytes == null &&
            pointer.x == expertMedia.hotspotX && pointer.y == expertMedia.hotspotY))
    }
    val hasCustomImage: Boolean get() = imageBytes != null
    fun imageCopy(): ByteArray? = imageBytes?.copyOf()
}

data class DownloadedDesign(val id: String, val title: String, val creatorId: String, val payload: CommunityDesignPayload)

interface CommunityTransferRepository {
    suspend fun createDraft(slot: Int, request: PublicationRequest, payload: CommunityDesignPayload): String
    suspend fun uploadDraftIcon(id: String, image: ByteArray)
    suspend fun publishDraft(id: String)
    suspend fun publishDraftWithIncarnation(id: String, expected: CommunityPointer): String? {
        publishDraft(id)
        return null
    }
    suspend fun hideOwnDesign(id: String)
    suspend fun hideNewPublication(id: String, incarnation: String, generationMs: Long): Boolean = false
    suspend fun downloadPublished(id: String): DownloadedDesign
    suspend fun downloadPublishedExpert(id: String): DownloadedDesign =
        throw CommunityOperationException(CommunityFailure.ACCESS, IllegalStateException("Expert catalog unavailable"))
}
