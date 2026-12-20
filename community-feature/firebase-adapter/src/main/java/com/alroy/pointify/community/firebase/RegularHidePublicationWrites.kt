package com.alroy.pointify.community.firebase

internal fun shouldUseRegularHideReceipt(
    isPreview: Boolean,
    publicationReceiptsEnabled: Boolean,
    hideReceiptsEnabled: Boolean = false
): Boolean = isPreview && publicationReceiptsEnabled && hideReceiptsEnabled

internal data class RegularHidePublicationWrites(
    val marker: Map<String, Any>,
    val receipt: Map<String, Any>
)

// The original immutable publication ID is also the one-hide-per-incarnation document ID.
internal fun regularHidePublicationWrites(
    designId: String,
    publicationOperationId: String,
    publishedAt: Any,
    requestTime: Any
): RegularHidePublicationWrites {
    require(publicationOperationId.matches(Regex("[0-9a-f]{64}")))
    return RegularHidePublicationWrites(
        marker = mapOf("status" to "hidden", "updatedAt" to requestTime),
        receipt = mapOf(
            "schema" to 1,
            "designId" to designId,
            "publicationOperationId" to publicationOperationId,
            "publishedAt" to publishedAt,
            "committedAt" to requestTime,
            "action" to "hide"
        )
    )
}
