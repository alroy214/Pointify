package com.alroy.pointify.community

enum class CatalogCollection { DESIGNS, EXPERT }

enum class CatalogOrder { NEWEST, POPULAR }

data class CatalogQuery(
    val category: CommunityCategory? = null,
    val order: CatalogOrder = CatalogOrder.NEWEST,
    val collection: CatalogCollection = CatalogCollection.DESIGNS,
    val creatorId: String? = null,
)

interface CatalogCursor

data class CatalogPage(val designs: List<GalleryDesign>, val next: CatalogCursor?)

interface CommunityCatalogRepository : CommunityGalleryRepository {
    suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor? = null): CatalogPage
    val supportsOwnerExpertCatalog: Boolean get() = false
    suspend fun loadOwnerExpertPage(owner: String, cursor: CatalogCursor?): CatalogPage =
        error("Verified Expert owner catalog unavailable")
    suspend fun loadIgnoredCreators(): Set<String>
    suspend fun isPublicCatalog(): Boolean = false
    override suspend fun loadGallery(): List<GalleryDesign> = loadPage(CatalogQuery()).designs
}

enum class ReportReason { SPAM, ABUSE, COPYRIGHT, UNSAFE_DESIGN, OTHER }

enum class ReportReceipt {
    COMPLETED, SAVED_PENDING, EXISTING, WAITING, RETRY, REJECTED, MISSING, UNKNOWN
}

enum class ReportAction { SUBMIT, RECOVER }

interface CommunityReportsRepository {
    val usesReportReceipt: Boolean get() = false

    suspend fun submitDesignReport(
        designId: String,
        reason: ReportReason,
        action: ReportAction
    ): ReportReceipt {
        require(action == ReportAction.SUBMIT)
        reportDesign(designId, reason, "")
        return ReportReceipt.COMPLETED
    }

    suspend fun reportDesign(designId: String, reason: ReportReason, details: String)
    suspend fun reportComment(designId: String, authorId: String, reason: ReportReason, details: String)
}
