package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.validHandle
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/**
 * Exact canonical profile and reserved handle removal. Requires an independently
 * sealed Firestore census of aliases/descendants and a current erasure fence.
 * It does not treat removal of one exact pair as proof of whole-account deletion.
 */
internal class FirebaseSparkCanonicalProfileStage(
    app: FirebaseApp,
    private val readFenceFromServer: suspend () -> SparkPrivateBackupErasure.Fence,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }
    private val store = FirebaseFirestore.getInstance(app)

    suspend fun run(lease: SparkPrivateBackupErasure.Fence, readOnly: Boolean = false): Boolean {
        if (!UID.matches(lease.uid) || !OP.matches(lease.jobId) || lease.accountCreatedAtMillis <= 0L) return false
        requireCurrent(lease)
        if (readFenceFromServer() != lease) return false
        requireCurrent(lease)
        val proofRef = store.collection("accountErasureProfileProofs").document(lease.jobId)
        val proof = proofRef.get(Source.SERVER).await()
        val handle = proof.getString("handle")
        if (handle != null && !validHandle(handle)) return false
        val proofRevision = proof.getString("censusRevision")?.takeIf(OP::matches) ?: return false
        if (!proof.exists() || proof.metadata.isFromCache || !proofMatches(lease, proof.data, handle, proofRevision)) return false
        requireCurrent(lease)
        val profileRef = store.collection("profiles").document(lease.uid)
        val avatarRef = store.collection("expertPublicProfileAvatars").document(lease.uid)
        if (handle == null) {
            val accepted = readOnly || store.runTransaction { tx ->
                requireCurrent(lease)
                if (!proofMatches(lease, tx.get(proofRef).data, null, proofRevision)) return@runTransaction false
                val profile = tx.get(profileRef)
                val avatar = tx.get(avatarRef)
                if (profile.exists()) return@runTransaction false
                if (avatar.exists()) tx.delete(avatarRef)
                true
            }.await()
            if (!accepted) return false
            val avatar = avatarRef.get(Source.SERVER).await()
            val profile = profileRef.get(Source.SERVER).await()
            val sameProof = proofRef.get(Source.SERVER).await()
            return !avatar.metadata.isFromCache && !avatar.exists() &&
                !profile.metadata.isFromCache && !profile.exists() && !sameProof.metadata.isFromCache &&
                proofMatches(lease, sameProof.data, null, proofRevision) &&
                readFenceFromServer() == lease && requireCurrent(lease)
        }
        val handleRef = store.collection("handles").document(handle)
        val accepted = readOnly || store.runTransaction { tx ->
            requireCurrent(lease)
            // Exact proof also gates the deployed deletion rules; this read pins it to the write.
            if (!proofMatches(lease, tx.get(proofRef).data, handle, proofRevision)) return@runTransaction false
            val profile = tx.get(profileRef)
            val claim = tx.get(handleRef)
            val avatar = tx.get(avatarRef)
            if (!profile.exists() && !claim.exists()) {
                if (avatar.exists()) tx.delete(avatarRef)
                return@runTransaction true
            }
            if (!profile.exists() || !claim.exists() ||
                profile.getString("handle") != handle || profile.getString("displayName") != handle ||
                claim.data != mapOf("uid" to lease.uid)
            ) return@runTransaction false
            if (avatar.exists()) tx.delete(avatarRef)
            tx.delete(handleRef)
            tx.delete(profileRef)
            true
        }.await()
        if (!accepted) return false
        requireCurrent(lease)
        // Use fresh online reads, never cache, tombstones, or local Auth state.
        val remainingAvatar = avatarRef.get(Source.SERVER).await()
        val remainingProfile = profileRef.get(Source.SERVER).await()
        val remainingClaim = handleRef.get(Source.SERVER).await()
        val currentProof = proofRef.get(Source.SERVER).await()
        return !remainingAvatar.metadata.isFromCache && !remainingAvatar.exists() &&
            !remainingProfile.metadata.isFromCache && !remainingClaim.metadata.isFromCache &&
            !currentProof.metadata.isFromCache &&
            !remainingProfile.exists() && !remainingClaim.exists() &&
            proofMatches(lease, currentProof.data, handle, proofRevision) &&
            readFenceFromServer() == lease && requireCurrent(lease)
    }

    private fun requireCurrent(lease: SparkPrivateBackupErasure.Fence): Boolean {
        val user = checkNotNull(auth.currentUser)
        check(user.isEmailVerified && user.uid == lease.uid && user.metadata?.creationTimestamp == lease.accountCreatedAtMillis)
        return true
    }

    private fun proofMatches(lease: SparkPrivateBackupErasure.Fence, row: Map<String, Any?>?, handle: String?, revision: String) =
        row != null && row.keys == PROOF_KEYS && row["schema"] == 1L && row["operation"] == lease.jobId &&
            row["ownerUid"] == lease.uid && row["createdAtMs"] == lease.accountCreatedAtMillis &&
            row["handle"] == handle && row["censusRevision"] == revision && row["state"] == (if (handle == null) "no_profile_no_handles" else "canonical_only_no_descendants")

    private companion object {
        val UID = Regex("[A-Za-z0-9_-]{1,128}")
        val OP = Regex("[a-f0-9]{64}")
        val PROOF_KEYS = setOf("schema", "operation", "ownerUid", "createdAtMs", "handle", "censusRevision", "state")
    }
}
