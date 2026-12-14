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
        /** Historical media/lineage only, excluding mutable private counters. */
        suspend fun independentlyVerifyLegacyPublicationAbsence(fence: SparkPrivateBackupErasure.Fence): Boolean
        /** Advance once after independent verification; no guessing after lost commit acknowledgement. */
        suspend fun markVerified(fence: SparkPrivateBackupErasure.Fence, candidate: FirebaseSparkExactExpertCommit.Candidate): Boolean
    }

    suspend fun run(fence: SparkPrivateBackupErasure.Fence): Boolean {
        when (val attributed = transport.readAttributed(fence)) {
            FirebaseSparkExactExpertCommit.OwnerResult.Empty -> Unit
            FirebaseSparkExactExpertCommit.OwnerResult.Unknown -> return false
            is FirebaseSparkExactExpertCommit.OwnerResult.Present -> {
                removeAttributed(fence, attributed.value)
                // Always re-enumerate on the next resume; no success on RPC acknowledgement.
                return false
            }
        }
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
    private suspend fun removeAttributed(
        fence: SparkPrivateBackupErasure.Fence,
        owned: FirebaseSparkExactExpertCommit.Attributed,
    ) {
        runExactAttributedErasure(owned,
            readExact = { transport.readAttributed(fence, it) },
            commit = { transport.commitExact(fence, it) },
        )
    }
}

/** Readback/retry policy kept separate from credential/RPC handling. */
internal suspend fun runExactAttributedErasure(
    owned: FirebaseSparkExactExpertCommit.Attributed,
    readExact: suspend (String) -> FirebaseSparkExactExpertCommit.OwnerResult,
    commit: suspend (FirebaseSparkExactExpertCommit.Candidate) -> FirebaseSparkExactExpertCommit.CommitOutcome,
): Boolean {
    val candidate = FirebaseSparkExactExpertCommit.Candidate(owned.publicationId, owned.updateTime, false)
    when (commit(candidate)) {
        FirebaseSparkExactExpertCommit.CommitOutcome.Unknown -> return false
        FirebaseSparkExactExpertCommit.CommitOutcome.Acknowledged ->
            return readExact(owned.publicationId) == FirebaseSparkExactExpertCommit.OwnerResult.Empty
        FirebaseSparkExactExpertCommit.CommitOutcome.Denied -> Unit
    }
    // No global feed read. Only when the server definitely rejected the exact
    // media-only write and a fresh owner query confirms the same version do we
    // try the single exact feed+media unlink. Rules reject no-op/wrong-owner.
    if (readExact(owned.publicationId) != FirebaseSparkExactExpertCommit.OwnerResult.Present(owned)) return false
    return commit(candidate.copy(reviewedInRecentFeed = true)) ==
        FirebaseSparkExactExpertCommit.CommitOutcome.Acknowledged &&
        readExact(owned.publicationId) == FirebaseSparkExactExpertCommit.OwnerResult.Empty
}
