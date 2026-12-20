package com.alroy.pointify.community.firebase

/** Facts read together from the current, already owner-bound design document. */
internal data class OwnerVisibilitySnapshot(
    val status: String?,
    val generationMs: Long?,
    val incarnation: Any?,
    val updatedAt: Any?,
    val proofPresent: Boolean,
    val proof: OwnerVisibilityProof?,
)

internal data class OwnerVisibilityProof(
    val prior: String,
    val generationMs: Long?,
    val incarnation: Any,
    val hiddenAt: Any,
)

internal fun ownerVisibilityRestorePrior(snapshot: OwnerVisibilitySnapshot): String? {
    if (snapshot.status != "hidden") return null
    val proof = snapshot.proof ?: return null
    if (!isOwnerVisibilityPrior(proof.prior) || proof.incarnation != snapshot.incarnation ||
        proof.hiddenAt != snapshot.updatedAt
    ) return null
    if (proof.generationMs != null &&
        (proof.generationMs <= 0 || proof.generationMs != snapshot.generationMs)
    ) return null
    return proof.prior
}

internal fun ownerVisibilityWrite(
    snapshot: OwnerVisibilitySnapshot,
    restore: Boolean,
    proofGeneration: Long?,
    requestTime: Any,
    deleteProof: Any,
): Map<String, Any> {
    if (restore) {
        val prior = checkNotNull(ownerVisibilityRestorePrior(snapshot))
        return mapOf("status" to prior, "ownerManualHide" to deleteProof, "updatedAt" to requestTime)
    }
    val prior = checkNotNull(snapshot.status)
    check(isOwnerVisibilityPrior(prior) && !snapshot.proofPresent)
    check(proofGeneration == null || proofGeneration > 0 && proofGeneration == snapshot.generationMs)
    val proof = mapOf(
        "prior" to prior,
        "generationMs" to proofGeneration,
        "incarnation" to checkNotNull(snapshot.incarnation),
        "hiddenAt" to requestTime,
    )
    return mapOf("status" to "hidden", "ownerManualHide" to proof, "updatedAt" to requestTime)
}

private fun isOwnerVisibilityPrior(status: String): Boolean = status == "draft" || status == "published"
