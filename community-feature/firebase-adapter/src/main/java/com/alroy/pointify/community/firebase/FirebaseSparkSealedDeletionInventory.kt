package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import java.net.URI
import kotlinx.coroutines.tasks.await

/** Reads generation-bound, server-owned deletion coverage; never asserts it from local state. */
internal class FirebaseSparkSealedDeletionInventory(
    app: FirebaseApp,
    override val exactExpertPreviewOrigins: Set<URI>,
) : FirebaseSparkDeletionInventory {
    private val auth = FirebaseAuth.getInstance(app)
    private val db = FirebaseFirestore.getInstance(app)

    init {
        require(app.options.projectId == "pointify-community-preview")
    }

    suspend fun isReady(subject: SparkErasureOwner): Boolean {
        if (!bound(subject)) return false
        val document = admission(subject).get(Source.SERVER).await()
        return reviewed(document, subject) != null && bound(subject)
    }

    fun reviewedRevision(tx: Transaction, subject: SparkErasureOwner): String? =
        if (bound(subject)) reviewed(tx.get(admission(subject)), subject)?.revision else null

    override suspend fun verifyVectorNamespaceClosed(
        fence: SparkPrivateBackupErasure.Fence,
    ): Boolean =
        readReviewed(fence) != null

    override suspend fun reviewedExpertPublicIds(
        fence: SparkPrivateBackupErasure.Fence,
    ): Set<String>? =
        readReviewed(fence)?.ids

    override suspend fun verifyVectorPublicLinksAndCachesAbsent(
        fence: SparkPrivateBackupErasure.Fence,
    ): Boolean {
        val subject = subject(fence) ?: return false
        val seal = readReviewed(fence) ?: return false
        val accepted = operation(subject).get(Source.SERVER).await()
        val receipt = accepted.getString("clientReceipt") ?: return false
        val requestedAt = accepted.getTimestamp("requestedAt") ?: return false
        if (accepted.metadata.isFromCache || !bound(subject) ||
            accepted.getString("uid") != subject.uid ||
            accepted.getLong("createdAtMs") != subject.createdAtMs ||
            accepted.getString("state") != "requested" || !HEX.matches(receipt)
        ) return false
        val proof = db.collection(VECTOR_COMPLETION).document(subject.operation)
            .get(Source.SERVER).await()
        val row = proof.data ?: return false
        val observedAt = proof.getTimestamp("observedAt") ?: return false
        return !proof.metadata.isFromCache && row.keys == VECTOR_KEYS &&
            row["schema"] == 1L && row["uid"] == subject.uid &&
            row["createdAtMs"] == subject.createdAtMs && row["operation"] == subject.operation &&
            row["clientReceipt"] == receipt && row["inventoryRevision"] == seal.revision &&
            row["state"] == "independently_verified_absent" && observedAt >= requestedAt &&
            bound(subject) && readReviewed(fence) == seal
    }

    private suspend fun readReviewed(fence: SparkPrivateBackupErasure.Fence): Seal? {
        val subject = subject(fence) ?: return null
        if (!bound(subject)) return null
        val document = admission(subject).get(Source.SERVER).await()
        val reviewed = reviewed(document, subject) ?: return null
        val accepted = operation(subject).get(Source.SERVER).await()
        return reviewed.takeIf {
            !accepted.metadata.isFromCache && accepted.getString("uid") == subject.uid &&
                accepted.getLong("createdAtMs") == subject.createdAtMs &&
                accepted.getString("inventoryRevision") == reviewed.revision && bound(subject)
        }
    }

    private fun admission(subject: SparkErasureOwner) =
        db.collection(INVENTORIES).document(subject.operation)

    private fun operation(subject: SparkErasureOwner) =
        db.collection(FirebaseSparkOwnerErasureSession.JOBS).document(subject.operation)

    private fun bound(subject: SparkErasureOwner): Boolean =
        auth.currentUser?.let(::owner) == subject

    private fun subject(fence: SparkPrivateBackupErasure.Fence): SparkErasureOwner? =
        SparkErasureOwner(fence.uid, fence.accountCreatedAtMillis)
            .takeIf { it.operation == fence.jobId }

    private fun reviewed(doc: DocumentSnapshot, subject: SparkErasureOwner): Seal? {
        val row = doc.data ?: return null
        if (doc.metadata.isFromCache || row.keys != INVENTORY_KEYS ||
            row["schema"] != 1L || row["uid"] != subject.uid ||
            row["createdAtMs"] != subject.createdAtMs || row["operation"] != subject.operation ||
            row["state"] != "complete_fenced_owner_inventory"
        ) return null
        val revision = (row["revision"] as? String)?.takeIf(HEX::matches) ?: return null
        val ids = strings(row["expertPublicIds"], 40) ?: return null
        val origins = strings(row["expertOrigins"], 2) ?: return null
        if (ids.any { !HEX.matches(it) } || (ids.isNotEmpty() && origins.isEmpty()) ||
            origins != exactExpertPreviewOrigins.map { it.toString() }.sorted()
        ) return null
        return Seal(revision, ids.toSet())
    }

    private fun strings(raw: Any?, max: Int): List<String>? {
        val members = raw as? List<*> ?: return null
        if (members.size > max) return null
        val validated = members.map { it as? String ?: return null }
        return validated.takeIf { it == it.distinct().sorted() }
    }

    private data class Seal(val revision: String, val ids: Set<String>)

    private companion object {
        const val INVENTORIES = "accountErasureRuntimeInventories"
        const val VECTOR_COMPLETION = "accountErasureRuntimeVectorAbsence"
        val HEX = Regex("[a-f0-9]{64}")
        val INVENTORY_KEYS = setOf(
            "schema", "uid", "createdAtMs", "operation", "state", "revision",
            "expertPublicIds", "expertOrigins",
        )
        val VECTOR_KEYS = setOf(
            "schema", "uid", "createdAtMs", "operation", "clientReceipt",
            "inventoryRevision", "state", "observedAt",
        )
    }
}
