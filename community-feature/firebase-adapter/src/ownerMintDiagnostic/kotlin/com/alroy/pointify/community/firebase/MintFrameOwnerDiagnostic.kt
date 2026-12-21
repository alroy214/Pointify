package com.alroy.pointify.community.firebase

import android.content.Context
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

/** Present only in the owner-diagnostic debug variant. No receiver, service, or product route. */
object MintFrameOwnerDiagnostic {
    suspend fun signInOnceFromAppPrivateInput(target: Context, config: CommunityFirebaseConfig) {
        val environment = FirebaseEnvironment.PREVIEW
        check(target.packageName == environment.packageName)
        val app = CommunityFirebaseBootstrap.initialize(target, environment, config)
        val auth = CommunityAuth(app, environment)
        check(auth.currentIdentity() == null)
        val request = target.filesDir.resolve("pointify-mint-read-once.json")
        val pair = try {
            check(request.isFile && request.length() in 1..4096)
            JSONObject(request.readText(Charsets.UTF_8))
        } finally {
            if (request.exists()) check(request.delete())
        }
        check(pair.keys().asSequence().toSet() == setOf("email", "password"))
        val email = pair.getString("email")
        val password = pair.getString("password")
        check(email.length in 4..128 && email.count { it == '@' } == 1 &&
            password.length in 8..128)
        // Same first-party SDK path as the standard Preview email sign-in. No Activity, no profile bootstrap.
        check(auth.signInWithEmail(email, password).emailVerified)
    }

    suspend fun readFromPersistedPreviewSession(
        target: Context, config: CommunityFirebaseConfig,
        requestedRecipe: String = "MINT", verifyGuest: Boolean = false,
    ): String {
        val environment = FirebaseEnvironment.PREVIEW
        check(target.packageName == environment.packageName)
        // The normal signed-in Preview uses this named bootstrap. Recreate only that SDK
        // instance after instrumentation restarts the process, without changing the account.
        // The repository fails closed if the existing, SDK-managed verified session is absent.
        val app = CommunityFirebaseBootstrap.initialize(target, environment, config)
        if (verifyGuest) FirebaseFirestore.getInstance(app).waitForPendingWrites().await()
        val repository = FirestoreCommunityRepository(app, environment)
        try {
            val recipe = ApprovedOwnerRecipe.valueOf(requestedRecipe)
            val guest = if (verifyGuest) ::readExactAnonymousRegular else null
            return when (val result = repository.reconcileApprovedMintFrame(recipe, guest)) {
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
