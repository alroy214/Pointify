package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp

/** Read-only authority for data the owner cannot securely enumerate directly. */
internal interface FirebaseSparkDeletionInventory {
    suspend fun verifyVectorNamespaceClosed(fence: SparkPrivateBackupErasure.Fence): Boolean

    suspend fun verifyPublicLinksAndCachesAbsent(fence: SparkPrivateBackupErasure.Fence): Boolean
    suspend fun independentlyAbsent(fence: SparkPrivateBackupErasure.Fence): Set<NativeSparkErasureScope>
}

internal fun composeFirebaseSparkDeletion(
    app: FirebaseApp,
    session: FirebaseSparkOwnerErasureSession,
    inventory: FirebaseSparkDeletionInventory,
    authLast: (suspend (String) -> NativeSparkTerminalProof?) -> NativeSparkAuthLast,
): NativeSparkVerifiedCleanupRunner {
    val progress = FirebaseSparkOwnerProgress(app)
    val readFence: suspend () -> SparkPrivateBackupErasure.Fence = {
        val receipt = checkNotNull(session.readCurrentPending()).receipt
        progress.readActiveFence(receipt)
    }
    val leaves = FirebaseSparkCanonicalLeaves(app, readFence)
    val currentJobs = FirebaseSparkCurrentJobsStage(app, readFence)
    val expertTransport = FirebaseSparkExactExpertCommit(app, readFence)
    val expertInventory = FirebaseSparkLegacyExpertInventory(app, readFence, expertTransport)
    val expertCount = FirebaseSparkOwnerPublicationCountStage(app, readFence, expertTransport, expertInventory)

    val terminal = authLast { receipt ->
        val expected = progress.read(receipt) ?: return@authLast null
        if (expected.next != null || readFence() != expected.fence) return@authLast null
        val independentlyAbsent = inventory.independentlyAbsent(expected.fence)
        if (progress.read(receipt) != expected || readFence() != expected.fence) return@authLast null
        NativeSparkTerminalProof(
            receipt,
            expected.fence.uid,
            expected.fence.accountCreatedAtMillis,
            independentlyAbsent,
        )
    }
    return NativeSparkVerifiedCleanupRunner(
        FirebaseSparkPrivateBackupStage(app, readFence),
        FirebaseSparkCanonicalProfileStage(app, readFence),
        FirebaseSparkExpertPublicationStage(expertTransport, expertInventory),
        FirebaseSparkCanonicalVectorStage(
            app, readFence, FirebaseSparkVectorInventory(app, readFence, inventory::verifyVectorNamespaceClosed),
        ),
        mapOf(
            NativeSparkErasureScope.CuratedAndSocial to leaves::eraseCuratedAndSocial,
            NativeSparkErasureScope.QuotaAndJobs to { lease ->
                leaves.eraseOwnerRecipeSlots(lease) && currentJobs.run(lease) && expertCount.run(lease)
            },
            NativeSparkErasureScope.PublicLinksAndCaches to inventory::verifyPublicLinksAndCachesAbsent,
        ),
        progress,
        terminal,
    )
}
