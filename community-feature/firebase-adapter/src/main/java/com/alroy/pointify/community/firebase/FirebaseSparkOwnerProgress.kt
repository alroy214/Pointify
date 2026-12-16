package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/**
 * Owner-scoped durable checkpoint. The ordinal schedules work; it never
 * authorizes deletion or substitutes for independent complete absence.
 */
internal class FirebaseSparkOwnerProgress(app: FirebaseApp) : NativeSparkVerifiedCleanupRunner.Progress {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }
    private val db = FirebaseFirestore.getInstance(app)

    override suspend fun read(receipt: String): NativeSparkVerifiedCleanupRunner.Checkpoint? {
        if (!FirebaseSparkOwnerErasureSession.HEX.matches(receipt)) return null
        val user = auth.currentUser ?: return null
        val owner = owner(user) ?: return null
        return db.runTransaction { tx ->
            checkBound(user, owner)
            val operation = tx.get(db.collection(FirebaseSparkOwnerErasureSession.JOBS).document(owner.operation))
            val checkedFence = tx.get(db.collection(FENCES).document(owner.operation))
            val progress = tx.get(db.collection(PROGRESS).document(owner.operation))
            checkpoint(owner, receipt, operation, checkedFence, progress)
        }.await().also { checkBound(user, owner) }
    }

    suspend fun readActiveFence(receipt: String): SparkPrivateBackupErasure.Fence =
        checkNotNull(read(receipt)?.fence)

    override suspend fun advance(expected: NativeSparkVerifiedCleanupRunner.Checkpoint): Boolean {
        val user = auth.currentUser ?: return false
        val owner = owner(user) ?: return false
        if (expected.ordinal !in 0 until STAGES.size ||
            expected.fence != SparkPrivateBackupErasure.Fence(owner.uid, owner.createdAtMs, owner.operation)
        ) return false
        val ref = db.collection(PROGRESS).document(owner.operation)
        return db.runTransaction { tx ->
            checkBound(user, owner)
            val operation = tx.get(db.collection(FirebaseSparkOwnerErasureSession.JOBS).document(owner.operation))
            val checkedFence = tx.get(db.collection(FENCES).document(owner.operation))
            val current = checkpoint(owner, expected.receipt, operation, checkedFence, tx.get(ref))
            if (current != expected) return@runTransaction false
            val next = expected.ordinal.toLong() + 1L
            tx.set(ref, mapOf(
                "schema" to 1L, "uid" to owner.uid, "createdAtMs" to owner.createdAtMs,
                "clientReceipt" to expected.receipt, "ordinal" to next, "revision" to next,
                "updatedAt" to FieldValue.serverTimestamp(),
            ))
            true
        }.await().also { checkBound(user, owner) }
    }

    private fun checkBound(user: FirebaseUser, binding: SparkErasureOwner) {
        check(auth.currentUser === user && owner(user) == binding)
    }

    private fun checkpoint(
        owner: SparkErasureOwner,
        receipt: String,
        operation: DocumentSnapshot,
        checkedFence: DocumentSnapshot,
        progress: DocumentSnapshot,
    ): NativeSparkVerifiedCleanupRunner.Checkpoint? {
        if (operation.metadata.isFromCache || checkedFence.metadata.isFromCache || progress.metadata.isFromCache ||
            operation.getLong("schema") != 1L || operation.getString("uid") != owner.uid ||
            operation.getLong("createdAtMs") != owner.createdAtMs ||
            operation.getString("clientReceipt") != receipt ||
            operation.getString("v2FreezeRevision")?.let(FirebaseSparkOwnerErasureSession.HEX::matches) != true ||
            operation.getString("inventoryRevision")?.let(FirebaseSparkOwnerErasureSession.HEX::matches) != true ||
            operation.getString("state") !in setOf("requested", "active") ||
            checkedFence.getLong("schema") != 1L || checkedFence.getString("uid") != owner.uid ||
            checkedFence.getLong("createdAtMs") != owner.createdAtMs ||
            checkedFence.getString("operation") != owner.operation ||
            checkedFence.getString("state") != "ready" ||
            checkedFence.getString("writerFenceContract") != "pointify-native-erasure-all-writers-v1"
        ) return null
        val ordinal = if (!progress.exists()) 0 else {
            val index = progress.getLong("ordinal") ?: return null
            if (index !in 1L..STAGES.size.toLong() || progress.getLong("revision") != index ||
                progress.getLong("schema") != 1L || progress.getString("uid") != owner.uid ||
                progress.getLong("createdAtMs") != owner.createdAtMs || progress.getString("clientReceipt") != receipt
            ) return null
            index.toInt()
        }
        return NativeSparkVerifiedCleanupRunner.Checkpoint(
            receipt,
            SparkPrivateBackupErasure.Fence(owner.uid, owner.createdAtMs, owner.operation),
            STAGES.getOrNull(ordinal),
            ordinal,
        )
    }

    internal companion object {
        const val FENCES = "communityAccountErasureOwnerFences"
        const val PROGRESS = "communityAccountErasureOwnerProgress"
        private val STAGES = listOf(
            NativeSparkErasureScope.CuratedAndSocial,
            NativeSparkErasureScope.VectorAndDescendants,
            NativeSparkErasureScope.ExpertCurrentAndLegacy,
            NativeSparkErasureScope.QuotaAndJobs,
            NativeSparkErasureScope.ProfileAndHandle,
            NativeSparkErasureScope.CloudBackup,
            NativeSparkErasureScope.PublicLinksAndCaches,
        )
    }
}
