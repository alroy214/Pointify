package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/**
 * Exact curated/authored-social leaves and canonical owner recipe slots.
 * The reviewed owner-only proof is admin-sealed; the deleting app never issues
 * it, cannot expand it, and cannot erase trusted jobs/quotas using this adapter.
 */
internal class FirebaseSparkCanonicalLeaves(
    app: FirebaseApp,
    private val readFenceFromServer: suspend () -> SparkPrivateBackupErasure.Fence,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }
    private val db = FirebaseFirestore.getInstance(app)

    suspend fun eraseCuratedAndSocial(lease: SparkPrivateBackupErasure.Fence): Boolean =
        erase(lease, Scope.CuratedSocial)

    suspend fun eraseOwnerRecipeSlots(lease: SparkPrivateBackupErasure.Fence): Boolean =
        erase(lease, Scope.RecipeSlots)

    suspend fun verifyCuratedAndSocialAbsent(lease: SparkPrivateBackupErasure.Fence): Boolean =
        erase(lease, Scope.CuratedSocial, readOnly = true)

    suspend fun verifyOwnerRecipeSlotsAbsent(lease: SparkPrivateBackupErasure.Fence): Boolean =
        erase(lease, Scope.RecipeSlots, readOnly = true)

    private suspend fun erase(
        lease: SparkPrivateBackupErasure.Fence,
        scope: Scope,
        readOnly: Boolean = false,
    ): Boolean {
        if (!UID.matches(lease.uid) || !HEX.matches(lease.jobId) || lease.accountCreatedAtMillis <= 0L) return false
        checkOwner(lease)
        if (readFenceFromServer() != lease) return false
        val proofRef = db.collection("accountErasureCanonicalLeavesProofs").document(lease.jobId)
        val initial = proofRef.get(Source.SERVER).await()
        val proof = parseProof(lease, initial) ?: return false
        val targetPaths = when (scope) {
            Scope.CuratedSocial -> listOf("expertPresetEntitlements/${lease.uid}") +
                proof.boardSlots.map { "expertPresetBoard/$it" } + proof.socialPaths
            Scope.RecipeSlots -> (1..10).map { "expertRecipeRequests/${lease.uid}/slots/$it" }
        }
        // Each scope is bounded. No directory/list requests; only exact approved IDs.
        val refs = targetPaths.map { db.document(it) }
        // Bound each transaction's Rules access-call budget and keep replay idempotent.
        for (group in if (readOnly) emptyList() else refs.zip(targetPaths).chunked(5)) {
            val committed = db.runTransaction { tx ->
                checkOwner(lease)
                if (parseProof(lease, tx.get(proofRef)) != proof) return@runTransaction false
                val observed = group.map { (ref, path) -> Triple(ref, path, tx.get(ref)) }
                if (observed.any { (_, path, snapshot) ->
                        snapshot.exists() && !safeExisting(path, snapshot, lease.uid)
                    }
                ) return@runTransaction false
                observed.forEach { (ref, _, snapshot) -> if (snapshot.exists()) tx.delete(ref) }
                true
            }.await()
            if (!committed) return false
        }
        checkOwner(lease)
        for (ref in refs) {
            val observed = ref.get(Source.SERVER).await()
            if (observed.metadata.isFromCache || observed.exists()) return false
        }
        val checked = proofRef.get(Source.SERVER).await()
        if (parseProof(lease, checked) != proof || readFenceFromServer() != lease) return false
        checkOwner(lease)
        return true
    }

    private fun checkOwner(lease: SparkPrivateBackupErasure.Fence) {
        val user = checkNotNull(auth.currentUser)
        check(user.isEmailVerified && user.uid == lease.uid &&
            user.metadata?.creationTimestamp == lease.accountCreatedAtMillis)
    }

    private data class Proof(val revision: String, val boardSlots: List<String>, val socialPaths: List<String>)

    private fun parseProof(lease: SparkPrivateBackupErasure.Fence, doc: DocumentSnapshot): Proof? {
        if (doc.metadata.isFromCache || !doc.exists() || doc.data?.keys != PROOF_KEYS ||
            doc.getLong("schema") != 1L || doc.getString("ownerUid") != lease.uid ||
            doc.getLong("createdAtMs") != lease.accountCreatedAtMillis ||
            doc.getString("operation") != lease.jobId ||
            doc.getString("state") != "closed_canonical_no_descendants"
        ) return null
        val revision = doc.getString("revision")?.takeIf(HEX::matches) ?: return null
        val boards = boundedPaths(doc.get("boardSlots"), 10) ?: return null
        val social = boundedPaths(doc.get("socialPaths"), 8) ?: return null
        if (!boards.all(BOARD_SLOT::matches) || !social.all { ownSocial(it, lease.uid) }) return null
        return Proof(revision, boards, social)
    }

    private fun boundedPaths(raw: Any?, max: Int): List<String>? {
        if (raw !is List<*> || raw.size > max) return null
        val entries = raw.map { it as? String ?: return null }
        return entries.takeIf { it == it.distinct().sorted() }
    }

    private fun ownSocial(path: String, uid: String): Boolean {
        val parts = path.split('/')
        if (parts.size != 4) return false
        return (parts[0] == "profiles" && parts[1] == uid && parts[2] == "blocks" && UID.matches(parts[3])) ||
            (parts[0] == "designs" && VECTOR.matches(parts[1]) &&
                parts[2] in SHARED_DESIGN_LEAVES && parts[3] == uid)
    }

    private fun safeExisting(path: String, doc: DocumentSnapshot, uid: String): Boolean {
        val fields = doc.data ?: return false
        return when {
            path.startsWith("expertPresetBoard/") -> fields.keys == setOf("ownerUid", "assetId", "status", "updatedAt") &&
                fields["ownerUid"] == uid && (fields["assetId"] as? String)?.let(HEX::matches) == true &&
                fields["status"] in setOf("published", "hidden") && fields["updatedAt"] is Timestamp
            path == "expertPresetEntitlements/$uid" -> fields.keys == setOf("enabled", "slot") &&
                fields["enabled"] is Boolean && (fields["slot"] as? String)?.let(BOARD_SLOT::matches) == true
            path.startsWith("expertRecipeRequests/$uid/slots/") ->
                fields.keys == setOf("ownerUid", "createdAt", "recipe") && fields["ownerUid"] == uid &&
                    fields["createdAt"] is Timestamp && fields["recipe"] is Map<*, *>
            else -> ownSocial(path, uid)
        }
    }

    private enum class Scope { CuratedSocial, RecipeSlots }

    private companion object {
        val UID = Regex("[A-Za-z0-9_-]{1,128}")
        val HEX = Regex("[a-f0-9]{64}")
        val BOARD_SLOT = Regex("b(?:0[1-9]|10)")
        val VECTOR = Regex("[A-Za-z0-9_-]{1,128}_(?:[1-9]|10)")
        val SHARED_DESIGN_LEAVES = setOf("stars", "reactions", "reports", "comments")
        val PROOF_KEYS = setOf("schema", "ownerUid", "createdAtMs", "operation", "state", "revision", "boardSlots", "socialPaths")
    }
}
