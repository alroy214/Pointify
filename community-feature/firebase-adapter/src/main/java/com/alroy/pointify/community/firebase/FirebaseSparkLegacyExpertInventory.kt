package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.time.Instant
import kotlinx.coroutines.tasks.await

/** Exact reviewed legacy IDs; only Firestore may confirm an ID is absent from both media and feed. */
internal class FirebaseSparkLegacyExpertInventory(
    app: FirebaseApp,
    private val readFence: suspend () -> SparkPrivateBackupErasure.Fence,
    private val current: FirebaseSparkExactExpertCommit,
) : FirebaseSparkExpertPublicationStage.Inventory {
    private val store = FirebaseFirestore.getInstance(app)
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }

    override suspend fun reviewedNext(
        fence: SparkPrivateBackupErasure.Fence,
    ): FirebaseSparkExpertPublicationStage.Page? {
        val entries = reviewed(fence) ?: return null
        val next = entries.firstOrNull { !exactPublicationAbsent(fence, it) }
        return FirebaseSparkExpertPublicationStage.Page(fence, next)
    }

    override suspend fun exactPublicationAbsent(
        fence: SparkPrivateBackupErasure.Fence,
        candidate: FirebaseSparkExactExpertCommit.Candidate,
    ): Boolean {
        if (!bound(fence) || readFence() != fence) return false
        val witness = try {
            manifest(fence).collection("absenceWitnesses").document(candidate.publicationId)
                .get(Source.SERVER).await()
        } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
            if (denied.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                return false
            }
            throw denied
        }
        return !witness.metadata.isFromCache && witness.getString("publicationId") == candidate.publicationId &&
            witness.getString("uid") == fence.uid && witness.getString("operation") == fence.jobId &&
            witness.getLong("createdAtMs") == fence.accountCreatedAtMillis && bound(fence) && readFence() == fence
    }

    override suspend fun independentlyVerifyCompleteExpertAbsence(fence: SparkPrivateBackupErasure.Fence): Boolean =
        independentlyVerifyLegacyPublicationAbsence(fence) &&
            current.readAttributed(fence) == FirebaseSparkExactExpertCommit.OwnerResult.Empty

    override suspend fun independentlyVerifyLegacyPublicationAbsence(fence: SparkPrivateBackupErasure.Fence): Boolean =
        reviewed(fence)?.all { exactPublicationAbsent(fence, it) } == true && bound(fence) && readFence() == fence

    override suspend fun markVerified(
        fence: SparkPrivateBackupErasure.Fence,
        candidate: FirebaseSparkExactExpertCommit.Candidate,
    ): Boolean = exactPublicationAbsent(fence, candidate)

    private suspend fun reviewed(
        fence: SparkPrivateBackupErasure.Fence,
    ): List<FirebaseSparkExactExpertCommit.Candidate>? {
        if (!bound(fence) || readFence() != fence) return null
        val doc = manifest(fence).get(Source.SERVER).await()
        if (doc.metadata.isFromCache || doc.getLong("schema") != 1L || doc.getString("uid") != fence.uid ||
            doc.getString("operation") != fence.jobId || doc.getLong("createdAtMs") != fence.accountCreatedAtMillis ||
            doc.getString("state") != "complete_fenced_legacy"
        ) return null
        val entries = doc.get("entries") as? List<*> ?: return null
        if (entries.size > 20) return null
        val candidates = entries.map {
            val entry = it as? Map<*, *> ?: return null
            val id = (entry["publicationId"] as? String)?.takeIf(FirebaseSparkOwnerErasureSession.HEX::matches)
                ?: return null
            val rawVersion = entry["updateTime"] as? String ?: return null
            val version = runCatching { Instant.parse(rawVersion) }.getOrNull() ?: return null
            val inFeed = entry["inRecentFeed"] as? Boolean ?: return null
            FirebaseSparkExactExpertCommit.Candidate(id, version, inFeed)
        }
        return candidates.takeIf { bound(fence) && it.distinctBy { row -> row.publicationId }.size == it.size }
    }

    private fun manifest(fence: SparkPrivateBackupErasure.Fence) =
        store.collection("accountErasureLegacyExpertClosures").document(fence.jobId)

    private fun bound(fence: SparkPrivateBackupErasure.Fence): Boolean =
        auth.currentUser?.let(::owner) == SparkErasureOwner(fence.uid, fence.accountCreatedAtMillis)
}
