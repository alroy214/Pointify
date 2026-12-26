package com.alroy.pointify.community.firebase

import java.util.UUID

internal data class RegularFirstPublicationWrites(
    val marker: Map<String, Any>,
    val head: Map<String, Any>,
    val receipt: Map<String, Any>
)

internal fun newRegularPublicationOperationId(): String =
    (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", "")

/**
 * Rules must reject any partial write and any reused operation.
 * The operation identifier is an idempotency key, not owner or generation proof.
 * Only Rules can bind canonical owner, current account generation and visibility,
 * draft-to-published status and server request time to all three writes.
 */
internal fun regularFirstPublicationWrites(
    designId: String,
    operationId: String,
    requestTime: Any
): RegularFirstPublicationWrites {
    require(operationId.matches(Regex("[0-9a-f]{64}")))
    val head = mapOf("schema" to 1, "operationId" to operationId, "committedAt" to requestTime)
    return RegularFirstPublicationWrites(
        marker = mapOf(
            "status" to "published",
            "updatedAt" to requestTime,
            "publishedAt" to requestTime
        ),
        head = head,
        receipt = head + mapOf("designId" to designId, "action" to "publish")
    )
}

/** Exact private current-owner Regular draft; hidden/legacy-published rows never get a new receipt. */
internal fun isFirstRegularPublicationDraft(
    designId: String, viewer: String, ownerUid: String?, slot: String?, version: Long?,
    hasImage: Boolean?, status: String?, hasPublishedAt: Boolean,
): Boolean {
    val number = slot?.toIntOrNull() ?: return false
    return number in 1..10 && slot == number.toString() && ownerUid == viewer &&
        designId == "${viewer}_$slot" && version == 1L && hasImage == false &&
        status == "draft" && !hasPublishedAt
}
