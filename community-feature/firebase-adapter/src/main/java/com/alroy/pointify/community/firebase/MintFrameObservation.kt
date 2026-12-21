package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityPointer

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

internal fun classifyApprovedMintFrame(rows: List<MintFrameSlot>): MintFrameObservation {
    if (rows.size > 10 || rows.any { it.slot !in 1..10 } ||
        rows.map { it.slot }.toSet().size != rows.size
    ) return MintFrameObservation.Unproven
    val matches = rows.filter { row ->
        val p = row.pointer
        // UI values are stored as Android Float settings serialized as Firestore numbers.
        p.shape == "ClassicArrow" && p.fill == 0xff222b30.toInt() && p.outline == 0xff86c8ab.toInt() &&
            p.size.toFloat() == 34f && p.stroke.toFloat() == 2.4f && p.opacity.toFloat() == 1f &&
            p.x.toFloat() == 0.18f && p.y.toFloat() == 0.10f
    }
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
