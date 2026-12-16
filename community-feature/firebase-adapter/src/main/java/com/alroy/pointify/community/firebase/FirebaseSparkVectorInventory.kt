package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/** Rereads all ten canonical slots and exactly the sealed leaves, never peer data. */
internal class FirebaseSparkVectorInventory(
    app: FirebaseApp,
    private val activeFence: suspend () -> SparkPrivateBackupErasure.Fence,
    private val namespaceClosed: suspend (SparkPrivateBackupErasure.Fence) -> Boolean,
) : FirebaseSparkCanonicalVectorStage.Inventory {
    private val db = FirebaseFirestore.getInstance(app)
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }

    override suspend fun reviewedSlot(fence: SparkPrivateBackupErasure.Fence) =
        if (!namespaceClosed(fence)) null else (1..10).firstNotNullOfOrNull { slot ->
            val proof = readReviewed(fence, slot) ?: return null
            proof.takeUnless { absent(it) }
        }

    override suspend fun independentCompleteAbsence(fence: SparkPrivateBackupErasure.Fence): Boolean =
        namespaceClosed(fence) && (1..10).all { slot ->
            readReviewed(fence, slot)?.let { absent(it) } == true
        }

    override suspend fun markSlotVerified(reviewed: FirebaseSparkCanonicalVectorStage.ReviewedSlot): Boolean =
        readReviewed(reviewed.fence, reviewed.slot) == reviewed && absent(reviewed)

    private suspend fun readReviewed(
        fence: SparkPrivateBackupErasure.Fence,
        slot: Int,
    ): FirebaseSparkCanonicalVectorStage.ReviewedSlot? {
        if (!ownerMatches(fence) || activeFence() != fence) return null
        val snap = db.collection("accountErasureVectorProofs").document(fence.jobId)
            .collection("slots").document(slot.toString()).get(Source.SERVER).await()
        if (!ownerMatches(fence) || snap.metadata.isFromCache || snap.getLong("schema") != 1L ||
            snap.getString("operation") != fence.jobId || snap.getString("uid") != fence.uid ||
            snap.getLong("createdAtMs") != fence.accountCreatedAtMillis ||
            snap.getString("state") != "complete_fenced_slot"
        ) return null
        val revision = snap.getString("revision")?.takeIf(FirebaseSparkOwnerErasureSession.HEX::matches)
            ?: return null
        val paths = snap.get("paths") as? List<*> ?: return null
        if (paths.size > 5 || paths.toSet().size != paths.size) return null
        val children = paths.map {
            val path = (it as? String)?.split('/') ?: return null
            if (path.size != 2) return null
            val (collection, id) = path
            val allowed = when (collection) {
                "payload" -> id == "icon"
                "stars", "reactions", "comments", "reports" -> id == fence.uid
                else -> false
            }
            if (!allowed) return null
            FirebaseSparkCanonicalVectorStage.Child(collection, id)
        }
        return FirebaseSparkCanonicalVectorStage.ReviewedSlot(fence, slot, revision, children)
    }

    private suspend fun absent(review: FirebaseSparkCanonicalVectorStage.ReviewedSlot): Boolean {
        val fence = review.fence
        if (!ownerMatches(fence) || activeFence() != fence) return false
        val root = db.collection("designs").document("${fence.uid}_${review.slot}")
        val leaves = review.children.map { root.collection(it.collection).document(it.id) }
        val absent = (listOf(root) + leaves).all {
            val saved = it.get(Source.SERVER).await()
            !saved.metadata.isFromCache && !saved.exists()
        }
        return absent && ownerMatches(fence) && activeFence() == fence
    }

    private fun ownerMatches(fence: SparkPrivateBackupErasure.Fence): Boolean =
        auth.currentUser?.let(::owner) == SparkErasureOwner(fence.uid, fence.accountCreatedAtMillis)
}
