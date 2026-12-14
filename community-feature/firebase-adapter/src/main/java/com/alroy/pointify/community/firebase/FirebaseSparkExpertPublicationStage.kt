package com.alroy.pointify.community.firebase

/** Native dispatch for exact Expert media. A complete census must include legacy lineage. */
internal class FirebaseSparkExpertPublicationStage(
    private val transport: FirebaseSparkExactExpertCommit,
    private val inventory: Inventory,
) {
    internal data class Page(
        val fence: SparkPrivateBackupErasure.Fence,
        val nextCandidate: FirebaseSparkExactExpertCommit.Candidate?,
    )
    internal interface Inventory {
        /** Reviewed complete owner inventory; unknown legacy media must not return an empty page. */
        suspend fun reviewedNext(fence: SparkPrivateBackupErasure.Fence): Page?
        /** Independent online media/feed proof; forbidden GET/unknown must return false. */
        suspend fun exactPublicationAbsent(fence: SparkPrivateBackupErasure.Fence, candidate: FirebaseSparkExactExpertCommit.Candidate): Boolean
        suspend fun independentlyVerifyCompleteExpertAbsence(fence: SparkPrivateBackupErasure.Fence): Boolean
        /** Advance once after independent verification; no guessing after lost commit acknowledgement. */
        suspend fun markVerified(fence: SparkPrivateBackupErasure.Fence, candidate: FirebaseSparkExactExpertCommit.Candidate): Boolean
    }

    suspend fun run(fence: SparkPrivateBackupErasure.Fence): Boolean {
        val page = inventory.reviewedNext(fence)?.takeIf { it.fence == fence } ?: return false
        val candidate = page.nextCandidate ?: return inventory.independentlyVerifyCompleteExpertAbsence(fence)
        if (!inventory.exactPublicationAbsent(fence, candidate)) {
            if (!transport.deleteExact(fence, candidate)) return false
            if (!inventory.exactPublicationAbsent(fence, candidate)) return false
        }
        // More work stays pending, even on the last exact document. A reread
        // must verify the overall scope and remaining legacy lineage separately.
        inventory.markVerified(fence, candidate)
        return false
    }
}
