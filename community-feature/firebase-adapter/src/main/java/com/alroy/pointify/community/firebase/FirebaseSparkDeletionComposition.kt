package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import java.net.URI

/** Read-only authority for data the owner cannot securely enumerate directly. */
internal interface FirebaseSparkDeletionInventory {
    suspend fun verifyVectorNamespaceClosed(fence: SparkPrivateBackupErasure.Fence): Boolean

    val exactExpertPreviewOrigins: Set<URI>

    /** Must be a generation-bound sealed inventory including IDs already absent from Firestore. */
    suspend fun reviewedExpertPublicIds(fence: SparkPrivateBackupErasure.Fence): Set<String>?

    /** Separate published vector surface, never silently substituted by an Expert catalog check. */
    suspend fun verifyVectorPublicLinksAndCachesAbsent(fence: SparkPrivateBackupErasure.Fence): Boolean
}

internal fun composeFirebaseSparkDeletion(
    app: FirebaseApp,
    session: FirebaseSparkOwnerErasureSession,
    inventory: FirebaseSparkDeletionInventory,
    authLast: (suspend (String) -> NativeSparkTerminalProof?) -> NativeSparkAuthLast,
    includeNamedProfiles: Boolean = false,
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

    val backup = FirebaseSparkPrivateBackupStage(app, readFence, includeNamedProfiles)
    val profile = FirebaseSparkCanonicalProfileStage(app, readFence)
    val vector = FirebaseSparkVectorInventory(app, readFence, inventory::verifyVectorNamespaceClosed)
    val expert = FirebaseSparkExpertPublicationStage(expertTransport, expertInventory)
    val visitor = inventory.exactExpertPreviewOrigins.takeIf { it.isNotEmpty() }
        ?.let(::FirebaseSparkGuestExpertObserver)
    val publicAbsence: suspend (SparkPrivateBackupErasure.Fence) -> Boolean = { lease ->
        val ids = inventory.reviewedExpertPublicIds(lease)
        val expertPublicAbsent = ids != null && (visitor?.exactReviewedMediaAbsent(ids) ?: ids.isEmpty())
        expertPublicAbsent &&
            inventory.verifyVectorPublicLinksAndCachesAbsent(lease) &&
            inventory.reviewedExpertPublicIds(lease) == ids && readFence() == lease
    }

    val terminal = authLast { receipt ->
        val expected = progress.read(receipt) ?: return@authLast null
        if (expected.next != null || readFence() != expected.fence) return@authLast null
        val lease = expected.fence
        val independentlyAbsent = buildSet {
            if (profile.run(lease, readOnly = true)) add(NativeSparkErasureScope.ProfileAndHandle)
            if (vector.independentCompleteAbsence(lease)) add(NativeSparkErasureScope.VectorAndDescendants)
            if (leaves.verifyCuratedAndSocialAbsent(lease)) add(NativeSparkErasureScope.CuratedAndSocial)
            if (expertInventory.independentlyVerifyCompleteExpertAbsence(lease)) {
                add(NativeSparkErasureScope.ExpertCurrentAndLegacy)
            }
            if (leaves.verifyOwnerRecipeSlotsAbsent(lease) && currentJobs.run(lease, readOnly = true) &&
                expertCount.run(lease, readOnly = true)
            ) add(NativeSparkErasureScope.QuotaAndJobs)
            if (backup.verifyAbsent(lease)) add(NativeSparkErasureScope.CloudBackup)
            if (publicAbsence(lease)) add(NativeSparkErasureScope.PublicLinksAndCaches)
        }
        if (progress.read(receipt) != expected || readFence() != expected.fence) return@authLast null
        NativeSparkTerminalProof(
            receipt,
            expected.fence.uid,
            expected.fence.accountCreatedAtMillis,
            independentlyAbsent,
        )
    }
    return NativeSparkVerifiedCleanupRunner(
        backup,
        profile,
        expert,
        FirebaseSparkCanonicalVectorStage(app, readFence, vector),
        mapOf(
            NativeSparkErasureScope.CuratedAndSocial to leaves::eraseCuratedAndSocial,
            NativeSparkErasureScope.QuotaAndJobs to { lease ->
                leaves.eraseOwnerRecipeSlots(lease) && currentJobs.run(lease) && expertCount.run(lease)
            },
            NativeSparkErasureScope.PublicLinksAndCaches to publicAbsence,
        ),
        progress,
        terminal,
    )
}
