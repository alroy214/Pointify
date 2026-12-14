package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseUser

/**
 * Integration point for the Application Worker and profile privacy gateway.
 * Its privileged read-only authorities are explicit: absence of any scope means
 * this provider must not be offered by the host or marked enabled in Firestore.
 */
internal class FirebaseSparkNativeErasureProvider(
    app: FirebaseApp,
    reauthenticateUser: suspend (FirebaseUser) -> Boolean,
    fenceCommunityAccess: () -> Unit,
    private val authority: Authority,
) {
    internal interface Authority {
        val vector: FirebaseSparkCanonicalVectorStage.Inventory
        val expert: FirebaseSparkExpertPublicationStage.Inventory
        val authProgress: NativeSparkAuthProgress

        suspend fun reconcileAfterAuthDispatch(receipt: String): NativeSparkWorkOutcome?
        suspend fun independentlyVerifyAll(receipt: String): NativeSparkTerminalProof?

        suspend fun verifyCuratedAndSocialAbsent(fence: SparkPrivateBackupErasure.Fence): Boolean
        suspend fun cleanupPrivilegedQuotaAndJobs(fence: SparkPrivateBackupErasure.Fence): Boolean
        suspend fun verifyPublicLinksAndCachesAbsent(fence: SparkPrivateBackupErasure.Fence): Boolean
    }

    val session: NativeSparkErasureSession = FirebaseSparkOwnerErasureSession(
        app, reauthenticateUser, fenceCommunityAccess,
    )
    private val progress = FirebaseSparkOwnerProgress(app)
    private val firebaseApp = app
    private val localAcknowledgement = NativeSparkLocalAuthAcknowledgement(app.applicationContext)

    suspend fun step(receipt: String): NativeSparkWorkOutcome {
        // A loss of the Firebase SDK session is not a completion signal.
        if (localAcknowledgement.contains(receipt)) return NativeSparkWorkOutcome.AuthDeletionAcknowledged
        authority.reconcileAfterAuthDispatch(receipt)?.let {
            if (it == NativeSparkWorkOutcome.AuthDeletionAcknowledged) return NativeSparkWorkOutcome.MoreWorkOrUnresolved
            if (it != NativeSparkWorkOutcome.VerifiedTerminal) return it
            // Even a completed reconciliation must still enter Auth-last's
            // independent, receipt/generation-bound verification path.
            return authLast().run(receipt)
        }
        val readFence = suspend { progress.readActiveFence(receipt) }
        val leaves = FirebaseSparkCanonicalLeaves(firebaseApp, readFence)
        val jobs = FirebaseSparkCurrentJobsStage(firebaseApp, readFence)
        val runner = NativeSparkVerifiedCleanupRunner(
            FirebaseSparkPrivateBackupStage(firebaseApp, readFence),
            FirebaseSparkCanonicalProfileStage(firebaseApp, readFence),
            FirebaseSparkExpertPublicationStage(FirebaseSparkExactExpertCommit(firebaseApp, readFence), authority.expert),
            FirebaseSparkCanonicalVectorStage(firebaseApp, readFence, authority.vector),
            mapOf(
                NativeSparkErasureScope.CuratedAndSocial to { fence ->
                    leaves.eraseCuratedAndSocial(fence) && authority.verifyCuratedAndSocialAbsent(fence)
                },
                NativeSparkErasureScope.QuotaAndJobs to { fence ->
                    // Retire exact job/review lineage after public media, before its source slots.
                    // The aggregate/legacy authority remains independent and cannot be a client phase bit.
                    jobs.run(fence) && authority.cleanupPrivilegedQuotaAndJobs(fence) &&
                        leaves.eraseOwnerRecipeSlots(fence)
                },
                NativeSparkErasureScope.PublicLinksAndCaches to authority::verifyPublicLinksAndCachesAbsent,
            ),
            progress,
            authLast(),
        )
        return runner.step(receipt)
    }

    private fun authLast() = NativeSparkAuthLast(firebaseApp, authority::independentlyVerifyAll, authority.authProgress, localAcknowledgement)
}
