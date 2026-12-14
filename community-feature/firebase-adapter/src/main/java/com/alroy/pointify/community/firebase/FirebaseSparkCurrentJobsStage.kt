package com.alroy.pointify.community.firebase

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.security.MessageDigest
import java.time.LocalDate
import kotlinx.coroutines.tasks.await

/** Fenced exact current-generation owner jobs, private reviews and per-owner counters. */
internal class FirebaseSparkCurrentJobsStage(
    app: FirebaseApp,
    private val readFenceFromServer: suspend () -> SparkPrivateBackupErasure.Fence,
) {
    private val auth = FirebaseAuth.getInstance(app).also {
        require(app.options.projectId == "pointify-community-preview")
    }
    private val db = FirebaseFirestore.getInstance(app)

    suspend fun run(fence: SparkPrivateBackupErasure.Fence, readOnly: Boolean = false): Boolean {
        if (!UID.matches(fence.uid) || fence.accountCreatedAtMillis <= 0L ||
            !HEX.matches(fence.jobId) || readFenceFromServer() != fence
        ) return false
        checkOwner(fence)
        val ownerKey = MessageDigest.getInstance("SHA-256")
            .digest(fence.uid.toByteArray(Charsets.US_ASCII))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val proofRef = db.collection("accountErasureCurrentJobsProofs").document(fence.jobId)
        val first = proofRef.get(Source.SERVER).await()
        val proof = if (first.metadata.isFromCache) null else parseProof(fence, first.data)
        if (proof == null) return false
        // Only private owner records. No Community counters, board, profile or registry path here.
        val groups = proof.ids.map { suffix ->
            val id = "$ownerKey-$suffix"
            listOf("expertV2TrustedJobs/$id", "expertV2PrivateReviews/$id")
        } + proof.days.map { day -> listOf("expertV2QuotaAccount/$day-$ownerKey") }
        for (paths in if (readOnly) emptyList() else groups) {
            checkOwner(fence)
            if (readFenceFromServer() != fence) return false
            val targets = paths.map { db.document(it) }
            val committed = db.runTransaction { tx ->
                checkOwner(fence)
                if (parseProof(fence, tx.get(proofRef).data) != proof) return@runTransaction false
                val existing = targets.map { tx.get(it) }
                if (existing.zip(paths).any { (row, path) ->
                        row.exists() && !ownsExact(path, row.data.orEmpty(), fence, ownerKey)
                    }
                ) return@runTransaction false
                targets.zip(existing).forEach { (target, row) ->
                    if (row.exists()) tx.delete(target)
                }
                true
            }.await()
            if (!committed) return false
        }
        // Re-read exact versions from the Firebase server, never cached/replayed responses.
        for (paths in groups) {
            for (path in paths) {
                val row = db.document(path).get(Source.SERVER).await()
                if (row.metadata.isFromCache || row.exists()) return false
            }
        }
        val refreshed = proofRef.get(Source.SERVER).await()
        if (refreshed.metadata.isFromCache || parseProof(fence, refreshed.data) != proof ||
            readFenceFromServer() != fence
        ) return false
        checkOwner(fence)
        return true
    }

    private fun ownsExact(path: String, data: Map<String, Any?>, fence: SparkPrivateBackupErasure.Fence, ownerKey: String): Boolean = when {
        path.startsWith("expertV2TrustedJobs/") ->
            data["owner"] == ownerKey &&
                (data["status"] in setOf("queued", "ready", "published") ||
                    (data["status"] == "erasing" && data["erasureOperation"] == fence.jobId &&
                        data["erasurePriorStatus"] in setOf("queued", "claimed", "ready", "published")))
        path.startsWith("expertV2PrivateReviews/") ->
            data["ownerUid"] == fence.uid
        path.startsWith("expertV2QuotaAccount/") ->
            data.keys == setOf("requests") && (data["requests"] as? Long)?.let { it >= 0 } == true
        else -> false
    }

    private fun parseProof(fence: SparkPrivateBackupErasure.Fence, data: Map<String, Any?>?): Proof? {
        if (data == null || data.keys != PROOF_KEYS || data["schema"] != 1L ||
            data["ownerUid"] != fence.uid || data["operation"] != fence.jobId ||
            data["createdAtMs"] != fence.accountCreatedAtMillis ||
            data["state"] != "closed_current_generation"
        ) return null
        val revision = (data["revision"] as? String)?.takeIf(HEX::matches) ?: return null
        val ids = entries(data["jobIds"], HEX::matches) ?: return null
        val days = entries(data["quotaDays"], ::isIsoDay) ?: return null
        return Proof(revision, ids, days)
    }

    private fun entries(raw: Any?, valid: (String) -> Boolean): List<String>? {
        if (raw !is List<*> || raw.size > 10) return null
        val list = raw.map { it as? String ?: return null }
        return list.takeIf { values -> values == values.distinct().sorted() && values.all(valid) }
    }

    private fun isIsoDay(value: String): Boolean =
        DAY.matches(value) && runCatching { LocalDate.parse(value).toString() == value }.getOrDefault(false)

    private fun checkOwner(fence: SparkPrivateBackupErasure.Fence) {
        val user = checkNotNull(auth.currentUser)
        check(user.isEmailVerified && user.uid == fence.uid &&
            user.metadata?.creationTimestamp == fence.accountCreatedAtMillis)
    }

    private data class Proof(val revision: String, val ids: List<String>, val days: List<String>)

    private companion object {
        val UID = Regex("[A-Za-z0-9_-]{1,128}")
        val HEX = Regex("[a-f0-9]{64}")
        val DAY = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        val PROOF_KEYS = setOf("schema", "ownerUid", "createdAtMs", "operation", "state", "revision", "jobIds", "quotaDays")
    }
}
