package com.alroy.pointify.community.firebase

import android.content.Context
import com.alroy.pointify.community.AccountIdentity
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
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

    data class NamedBackupRead(val account: FirebaseBackupAccountIncarnation, val bytes: ByteArray?)

    suspend fun readExistingNamedBackup(target: Context, config: CommunityFirebaseConfig): NamedBackupRead {
        val env = FirebaseEnvironment.PREVIEW
        check(target.packageName == env.packageName)
        val app = CommunityFirebaseBootstrap.initialize(target, env, config)
        check(app.options.projectId == "pointify-community-preview")
        val user = checkNotNull(FirebaseAuth.getInstance(app).currentUser)
        check(user.isEmailVerified)
        val profile = FirebaseFirestore.getInstance(app).collection("profiles")
            .document(user.uid).get(Source.SERVER).await()
        check(profile.exists() && !profile.metadata.isFromCache && !profile.metadata.hasPendingWrites() &&
            profile.getString("handle") == "pixel_otter_0260" && profile.getString("displayName") == "pixel_otter_0260")
        val lease = VerifiedCommunityBackupLease()
        lease.reconcile(AccountIdentity(user.uid, true))
        val gateway = FirebasePreviewBackup(app, lease)
        try {
            val identity = checkNotNull(gateway.identity.value)
            val account = checkNotNull(gateway.accountIncarnation(identity))
            check(account.uid == user.uid)
            return NamedBackupRead(account, gateway.reviewNamedProfiles(identity)?.bytes)
        } finally {
            gateway.close()
            lease.reconcile(null)
        }
    }

    suspend fun exactSavedPublicationReceipt(
        target: Context, config: CommunityFirebaseConfig, localId: String, revision: String,
    ): String {
        val environment = FirebaseEnvironment.PREVIEW
        check(target.packageName == environment.packageName)
        val app = CommunityFirebaseBootstrap.initialize(target, environment, config)
        check(app.options.projectId == "pointify-community-preview")
        val auth = FirebaseAuth.getInstance(app)
        val owner = checkNotNull(auth.currentUser)
        check(owner.isEmailVerified)
        val uid = owner.uid
        val generation = checkNotNull(owner.metadata).creationTimestamp
        check(generation > 0)
        val db = FirebaseFirestore.getInstance(app)
        val profile = db.collection("profiles").document(uid).get(Source.SERVER).await()
        check(profile.exists() && !profile.metadata.isFromCache && !profile.metadata.hasPendingWrites())
        check(profile.getString("handle") == "pixel_otter_0260" &&
            profile.getString("displayName") == "pixel_otter_0260")
        val raw = target.getSharedPreferences("owned_publication_links", Context.MODE_PRIVATE)
            .getString("$uid:$localId", null) ?: return "missing"
        check(raw.length in 1..1024)
        val link = JSONObject(raw)
        check(link.keys().asSequence().toSet() == setOf("id", "incarnation", "revision"))
        if (link.getString("revision") != revision) return "conflict"
        val id = link.getString("id")
        val slot = id.removePrefix(uid + "_").toIntOrNull() ?: return "conflict"
        if (slot !in 1..10 || id != "${uid}_$slot") return "conflict"
        val snap = db.collection("designs").document(id).get(Source.SERVER).await()
        if (!snap.exists() || snap.metadata.isFromCache || snap.metadata.hasPendingWrites()) return "conflict"
        val created = snap.getTimestamp("createdAt") ?: return "conflict"
        if (snap.getString("ownerUid") != uid || snap.getString("slot") != slot.toString() ||
            link.getString("incarnation") != "${created.seconds}:${created.nanoseconds}" ||
            snap.getString("status") != "published" || snap.getBoolean("hasImage") != false ||
            snap.getTimestamp("publishedAt") == null || auth.currentUser?.uid != uid ||
            auth.currentUser?.metadata?.creationTimestamp != generation || auth.currentUser?.isEmailVerified != true
        ) return "conflict"
        return "published"
    }

    suspend fun readFromPersistedPreviewSession(
        target: Context, config: CommunityFirebaseConfig,
        requestedRecipe: String = "MINT", verifyGuest: Boolean = false,
    ): String {
        var stage = OwnerProofStage.BOOTSTRAP
        try {
            val environment = FirebaseEnvironment.PREVIEW
            check(target.packageName == environment.packageName)
            // The normal signed-in Preview uses this named bootstrap. Recreate only that SDK
            // instance after instrumentation restarts the process, without changing the account.
            // The repository fails closed if the existing, SDK-managed verified session is absent.
            val app = CommunityFirebaseBootstrap.initialize(target, environment, config)
            if (verifyGuest) {
                stage = OwnerProofStage.PENDING_WRITES
                FirebaseFirestore.getInstance(app).waitForPendingWrites().await()
            }
            stage = OwnerProofStage.SESSION
            val repository = FirestoreCommunityRepository(app, environment)
            try {
                val recipe = ApprovedOwnerRecipe.valueOf(requestedRecipe)
                val guest = if (verifyGuest) ::readExactAnonymousRegular else null
                var conflict: String? = null
                return when (val result = repository.reconcileApprovedMintFrame(
                    recipe, guest, describeConflict = { conflict = it }, diagnosticStage = { stage = it },
                )) {
                    MintFrameObservation.NotObserved -> "not_observed"
                    MintFrameObservation.Unproven -> if (verifyGuest) {
                        conflict?.let { "conflict|$it" } ?: "unproven|${stage.name}"
                    } else "unproven"
                    is MintFrameObservation.Found -> listOf(
                        "found", result.slot, result.status, result.createdSeconds, result.createdNanos,
                        result.publishedSeconds ?: "-", result.publishedNanos ?: "-",
                    ).joinToString("|")
                }
            } finally {
                repository.closeSession()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (!verifyGuest) throw IllegalStateException("Native owner evidence unavailable")
            return "unproven|${stage.name}"
        }
    }
}
