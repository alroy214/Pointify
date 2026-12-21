package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer

// Closed labels for the authenticated review-only owner diagnostic; no identifiers or provider detail.
internal enum class OwnerProofStage {
    BOOTSTRAP, PENDING_WRITES, SESSION, PROFILE_INITIAL, INVENTORY,
    CLASSIFICATION, NEAR_VECTOR, ANONYMOUS_WITNESS, ROW_REREAD, PROFILE_FINAL,
}

internal data class MintFrameSlot(
    val slot: Int, val status: String, val pointer: CommunityPointer,
    val createdSeconds: Long, val createdNanos: Int,
    val publishedSeconds: Long?, val publishedNanos: Int?,
)

internal sealed interface MintFrameObservation {
    /** No match among complete observed point reads; not a promise of global absence or permission to retry. */
    data object NotObserved : MintFrameObservation
    data object Unproven : MintFrameObservation
    /** No UID, document ID, token, raw vector or any other cursor is returned. */
    data class Found(
        val slot: Int, val status: String, val createdSeconds: Long, val createdNanos: Int,
        val publishedSeconds: Long?, val publishedNanos: Int?,
    ) : MintFrameObservation
}

internal enum class ApprovedOwnerRecipe(
    val shape: String, val fill: Int, val outline: Int, val size: Float,
    val stroke: Float, val x: Float, val y: Float,
) {
    MINT("ClassicArrow", 0xff222b30.toInt(), 0xff86c8ab.toInt(), 34f, 2.4f, 0.18f, 0.10f),
    AMBER("Diamond", 0xffdfa84c.toInt(), 0xff593616.toInt(), 36f, 2.6f, 0.50f, 0.50f),
    IVORY("Arrow", 0xfffff3d8.toInt(), 0xff223968.toInt(), 34f, 2.2f, 0.16f, 0.12f),
    ;

    fun matches(p: CommunityPointer): Boolean =
        p.shape == shape && p.fill == fill && p.outline == outline && p.size.toFloat() == size &&
            p.stroke.toFloat() == stroke && p.opacity.toFloat() == 1f &&
            p.x.toFloat() == x && p.y.toFloat() == y

    // Same palette or one unchanged color on the same shape may be a mis-scaled attempt.
    fun suspicious(p: CommunityPointer): Boolean =
        (p.fill == fill && p.outline == outline) ||
            (p.shape == shape && (p.fill == fill || p.outline == outline))
}

internal fun classifyApprovedMintFrame(
    rows: List<MintFrameSlot>,
    recipe: ApprovedOwnerRecipe = ApprovedOwnerRecipe.MINT,
): MintFrameObservation {
    if (rows.size > 10 || rows.any { it.slot !in 1..10 } ||
        rows.map { it.slot }.toSet().size != rows.size
    ) return MintFrameObservation.Unproven
    val matches = rows.filter { recipe.matches(it.pointer) }
    if (matches.isEmpty()) return MintFrameObservation.NotObserved
    val found = matches.singleOrNull() ?: return MintFrameObservation.Unproven
    if (found.createdSeconds <= 0 || found.createdNanos !in 0..999999999 ||
        found.status !in setOf("published", "draft", "hidden", "account_hidden") ||
        (found.publishedSeconds == null) != (found.publishedNanos == null)
    ) return MintFrameObservation.Unproven
    val seconds = found.publishedSeconds
    val nanos = found.publishedNanos
    if (seconds != null && nanos != null &&
        (nanos !in 0..999999999 || seconds < found.createdSeconds ||
            (seconds == found.createdSeconds && nanos < found.createdNanos))
    ) return MintFrameObservation.Unproven
    if ((found.status == "draft" && seconds != null) || (found.status == "published" && seconds == null)) {
        return MintFrameObservation.Unproven
    }
    return MintFrameObservation.Found(
        found.slot, found.status, found.createdSeconds, found.createdNanos, seconds, nanos,
    )
}

// Fixed status order: draft, published, hidden, account_hidden. The mask is never per-row.
internal fun summarizeApprovedMintFrame(
    rows: List<MintFrameSlot>,
    recipe: ApprovedOwnerRecipe = ApprovedOwnerRecipe.MINT,
): String {
    val statuses = listOf("draft", "published", "hidden", "account_hidden")
    require(rows.size <= 10 && rows.all { it.slot in 1..10 && it.status in statuses } &&
        rows.map { it.slot }.toSet().size == rows.size)
    val exact = IntArray(statuses.size)
    val near = IntArray(statuses.size)
    var mask = 0
    for (row in rows) {
        val p = row.pointer
        val status = statuses.indexOf(row.status)
        if (recipe.matches(p)) {
            exact[status]++
        } else if (recipe.suspicious(p)) {
            near[status]++
            if (p.shape != recipe.shape) mask = mask or 1
            if (p.fill != recipe.fill || p.outline != recipe.outline) mask = mask or 2
            if (p.size.toFloat() != recipe.size || p.stroke.toFloat() != recipe.stroke) mask = mask or 4
            if (p.opacity.toFloat() != 1f) mask = mask or 8
            if (p.x.toFloat() != recipe.x || p.y.toFloat() != recipe.y) mask = mask or 16
        }
    }
    return "exact=${exact.joinToString(",")};near=${near.joinToString(",")};mask=$mask"
}

internal fun requiresOwnerRecipeConflict(
    observation: MintFrameObservation,
    hasNearMatch: Boolean,
): Boolean = observation == MintFrameObservation.Unproven ||
    (observation == MintFrameObservation.NotObserved && hasNearMatch)

/** Owner-approved protected serial preflight only. It never changes an existing publication. */
internal fun singlePublishedGeometryNeighbor(rows: List<MintFrameSlot>, recipe: ApprovedOwnerRecipe): Boolean {
    if (classifyApprovedMintFrame(rows, recipe) != MintFrameObservation.NotObserved) return false
    val row = rows.filter { recipe.suspicious(it.pointer) }.singleOrNull() ?: return false
    val at = row.publishedSeconds ?: return false
    val nanos = row.publishedNanos ?: return false
    val p = row.pointer
    return row.status == "published" && row.createdSeconds > 0 && row.createdNanos in 0..999999999 &&
        nanos in 0..999999999 && (at > row.createdSeconds || (at == row.createdSeconds && nanos >= row.createdNanos)) &&
        p.shape == recipe.shape && p.fill == recipe.fill && p.outline == recipe.outline &&
        p.opacity.toFloat() == 1f && p.x.toFloat() == recipe.x && p.y.toFloat() == recipe.y &&
        (p.size.toFloat() != recipe.size || p.stroke.toFloat() != recipe.stroke)
}
