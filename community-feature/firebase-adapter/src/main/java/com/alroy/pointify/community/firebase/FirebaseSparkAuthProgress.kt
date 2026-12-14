package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Transaction
import kotlinx.coroutines.tasks.await

/** Owner-only one-attempt ledger. This does not certify that cleanup or Auth deletion succeeded. */
internal class FirebaseSparkAuthProgress(app: FirebaseApp) : NativeSparkAuthProgress {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }
    private val db = FirebaseFirestore.getInstance(app)
    private val cleanupProgress = FirebaseSparkOwnerProgress(app)

    override suspend fun readCheckpoint(receipt: String): NativeSparkAuthCheckpoint? =
        transition(receipt) { _, _, checkpoint -> checkpoint }

    override suspend fun reserveAuthAttempt(expected: NativeSparkAuthCheckpoint): Boolean {
        if (expected.phase != NativeSparkAuthPhase.Ready) return false
        return transition(expected.receipt) { tx, ref, current ->
            if (current != expected) return@transition false
            tx.set(
                ref,
                mapOf(
                    "schema" to 1L,
                    "uid" to current.uid,
                    "createdAtMs" to current.createdAtMillis,
                    "clientReceipt" to current.receipt,
                    "phase" to "attempt_recorded",
                    "updatedAt" to FieldValue.serverTimestamp(),
                ),
            )
            true
        } == true
    }

    override suspend fun requireFreshConfirmation(expected: NativeSparkAuthCheckpoint): Boolean {
        if (expected.phase != NativeSparkAuthPhase.AttemptRecorded) return false
        return transition(expected.receipt) { tx, ref, current ->
            if (current != expected) return@transition false
            tx.update(ref, "phase", "needs_fresh_confirmation", "updatedAt", FieldValue.serverTimestamp())
            true
        } == true
    }

    // An ordinary client cannot independently query the Auth directory.
    // The exact successful self-delete RPC is handled by NativeSparkAuthLast.
    override suspend fun observeTerminalAbsence(receipt: String): NativeSparkTerminalObservation? = null

    private suspend fun <T> transition(
        receipt: String,
        action: (
            Transaction,
            DocumentReference,
            NativeSparkAuthCheckpoint,
        ) -> T,
    ): T? {
        val user = auth.currentUser ?: return null
        val binding = owner(user) ?: return null
        val completion = cleanupProgress.read(receipt) ?: return null
        if (!sameOwner(user, binding) || completion.ordinal != NativeSparkErasureScope.entries.size ||
            completion.fence != SparkPrivateBackupErasure.Fence(binding.uid, binding.createdAtMs, binding.operation)
        ) return null
        val ref = db.collection("communityAccountErasureAuthAttempts").document(binding.operation)
        val result = db.runTransaction { tx ->
            check(sameOwner(user, binding))
            val phase = phase(tx.get(ref), binding, receipt) ?: return@runTransaction null
            action(tx, ref, NativeSparkAuthCheckpoint(receipt, binding.uid, binding.createdAtMs, phase))
        }.await()
        return result.takeIf { sameOwner(user, binding) }
    }

    private fun sameOwner(user: FirebaseUser, binding: SparkErasureOwner): Boolean =
        auth.currentUser === user && owner(user) == binding

    private fun phase(
        document: DocumentSnapshot,
        binding: SparkErasureOwner,
        receipt: String,
    ): NativeSparkAuthPhase? {
        if (document.metadata.isFromCache) return null
        if (!document.exists()) return NativeSparkAuthPhase.Ready
        if (document.getLong("schema") != 1L || document.getString("uid") != binding.uid ||
            document.getLong("createdAtMs") != binding.createdAtMs || document.getString("clientReceipt") != receipt
        ) return null
        return when (document.getString("phase")) {
            "attempt_recorded" -> NativeSparkAuthPhase.AttemptRecorded
            "needs_fresh_confirmation" -> NativeSparkAuthPhase.NeedsFreshConfirmation
            else -> null
        }
    }
}
