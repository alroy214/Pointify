package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/**
 * Exact canonical vector slot deletion. An independently sealed Firestore
 * census must prove the complete list of descendants and no unindexed legacy
 * rows; an Android collection query on its own cannot establish this.
 */
internal class FirebaseSparkCanonicalVectorStage(
    app: FirebaseApp,
    private val readFenceFromServer: suspend () -> SparkPrivateBackupErasure.Fence,
    private val inventory: Inventory,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }
    private val store = FirebaseFirestore.getInstance(app)

    internal data class Child(val collection: String, val id: String)
    internal data class ReviewedSlot(
        val fence: SparkPrivateBackupErasure.Fence,
        val slot: Int,
        val proofRevision: String,
        val children: List<Child>,
    )
    internal interface Inventory {
        /** Null means no actionable review, not verified absence. */
        suspend fun reviewedSlot(fence: SparkPrivateBackupErasure.Fence): ReviewedSlot?
        suspend fun independentCompleteAbsence(fence: SparkPrivateBackupErasure.Fence): Boolean
        suspend fun markSlotVerified(reviewed: ReviewedSlot): Boolean
    }

    suspend fun run(fence: SparkPrivateBackupErasure.Fence): Boolean {
        if (!OWNER_UID.matches(fence.uid) || !SHA.matches(fence.jobId)) return false
        verifyOwner(fence)
        if (readFenceFromServer() != fence) return false
        val accepted = inventory.reviewedSlot(fence) ?: return inventory.independentCompleteAbsence(fence)
        if (accepted.fence != fence || accepted.slot !in 1..10 || !SHA.matches(accepted.proofRevision)
            || accepted.children.size > 5 || accepted.children.toSet().size != accepted.children.size
            || !accepted.children.all { canonicalChild(it, fence.uid) }
        ) return false
        val root = store.collection("designs").document("${fence.uid}_${accepted.slot}")
        val proof = store.collection("accountErasureVectorProofs").document(fence.jobId)
            .collection("slots").document(accepted.slot.toString())
        val descendants = accepted.children.map { root.collection(it.collection).document(it.id) }
        val paths = accepted.children.map { "${it.collection}/${it.id}" }.sorted()
        fun proofMatches(data: Map<String, Any?>?): Boolean =
            data != null && data.keys == PROOF_KEYS && data["schema"] == 1L &&
                data["uid"] == fence.uid && data["operation"] == fence.jobId &&
                data["createdAtMs"] == fence.accountCreatedAtMillis &&
                data["revision"] == accepted.proofRevision && data["paths"] == paths &&
                data["state"] == "complete_fenced_slot"

        val committed = store.runTransaction { tx ->
            verifyOwner(fence)
            if (!proofMatches(tx.get(proof).data)) return@runTransaction false
            val design = tx.get(root)
            val before = descendants.map { tx.get(it) }
            if (!design.exists()) return@runTransaction before.none { it.exists() }
            if (design.getString("ownerUid") != fence.uid ||
                design.getString("slot") != accepted.slot.toString()
            ) return@runTransaction false
            descendants.zip(before).forEach { (ref, snapshot) ->
                if (snapshot.exists()) tx.delete(ref)
            }
            tx.delete(root)
            true
        }.await()
        if (!committed) return false
        verifyOwner(fence)
        val independentlyRead = (listOf(root) + descendants).map { it.get(Source.SERVER).await() }
        val sameProof = proof.get(Source.SERVER).await()
        if (independentlyRead.any { it.exists() || it.metadata.isFromCache } ||
            sameProof.metadata.isFromCache || !proofMatches(sameProof.data) ||
            readFenceFromServer() != fence
        ) return false
        verifyOwner(fence)
        inventory.markSlotVerified(accepted)
        // Scope completion is a separate independent census after every exact bundle.
        return false
    }

    private fun verifyOwner(fence: SparkPrivateBackupErasure.Fence) {
        val user = checkNotNull(auth.currentUser)
        check(user.isEmailVerified && user.uid == fence.uid && user.metadata?.creationTimestamp == fence.accountCreatedAtMillis)
    }

    private fun canonicalChild(child: Child, uid: String) = when (child.collection) {
        "payload" -> child.id == "icon"
        "stars", "reactions", "comments", "reports" -> child.id == uid
        else -> false
    }

    private companion object {
        val OWNER_UID = Regex("[A-Za-z0-9_-]{1,128}")
        val SHA = Regex("[a-f0-9]{64}")
        val PROOF_KEYS = setOf("schema", "operation", "uid", "createdAtMs", "revision", "paths", "state")
    }
}
