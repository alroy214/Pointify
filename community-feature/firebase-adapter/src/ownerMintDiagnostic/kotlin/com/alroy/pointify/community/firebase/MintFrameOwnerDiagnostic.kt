package com.alroy.pointify.community.firebase

import android.content.Context

/** Present only in the owner-diagnostic debug variant. No receiver, service, route, or account input. */
object MintFrameOwnerDiagnostic {
    suspend fun readFromPersistedPreviewSession(target: Context, config: CommunityFirebaseConfig): String {
        val environment = FirebaseEnvironment.PREVIEW
        check(target.packageName == environment.packageName)
        // The normal signed-in Preview uses this named bootstrap. Recreate only that SDK
        // instance after instrumentation restarts the process, without changing the account.
        // The repository fails closed if the existing, SDK-managed verified session is absent.
        val app = CommunityFirebaseBootstrap.initialize(target, environment, config)
        val repository = FirestoreCommunityRepository(app, environment)
        try {
            return when (val result = repository.reconcileApprovedMintFrame()) {
                MintFrameObservation.NotObserved -> "not_observed"
                MintFrameObservation.Unproven -> "unproven"
                is MintFrameObservation.Found -> listOf(
                    "found", result.slot, result.status, result.createdSeconds, result.createdNanos,
                    result.publishedSeconds ?: "-", result.publishedNanos ?: "-",
                ).joinToString("|")
            }
        } finally {
            repository.closeSession()
        }
    }
}
