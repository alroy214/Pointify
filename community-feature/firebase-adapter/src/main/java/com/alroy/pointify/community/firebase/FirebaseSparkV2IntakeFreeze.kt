package com.alroy.pointify.community.firebase

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Transaction
import java.security.MessageDigest
import java.time.Instant

/**
 * Freeze the closed fresh-account V2 lane in the same transaction as consent.
 * Existing trusted writers reread the exact slot version and job status, so
 * a conflicting claim, result or publish cannot outlive this transaction.
 */
internal class FirebaseSparkV2IntakeFreeze(private val db: FirebaseFirestore) {
    data class Plan(
        val revision: String,
        val liveSlots: List<DocumentReference>,
        val liveJobs: List<Pair<DocumentReference, String>>,
    )

    fun inspect(tx: Transaction, owner: SparkErasureOwner): Plan? {
        val proofRef = db.collection("accountErasureV2FreezeProofs").document(owner.operation)
        val proof = tx.get(proofRef).data ?: return null
        if (proof.keys != PROOF_KEYS || proof["schema"] != 1L || proof["uid"] != owner.uid ||
            proof["createdAtMs"] != owner.createdAtMs || proof["operation"] != owner.operation ||
            proof["state"] != "closed_current_v2_only"
        ) return null
        val revision = (proof["revision"] as? String)?.takeIf(HEX::matches) ?: return null
        val expectedSlots = canonicalList(proof["slots"], SLOT::matches) ?: return null
        val jobIds = canonicalList(proof["jobIds"], HEX::matches) ?: return null
        val slots = db.collection("expertRecipeRequests").document(owner.uid).collection("slots")
        val observed = (1..10).map { tx.get(slots.document(it.toString())) }
        val present = observed.filter { it.exists() }
        if (present.map { it.id }.sorted() != expectedSlots) return null
        for (slot in present) {
            val timestamp = slot.getTimestamp("createdAt") ?: return null
            if (slot.getString("ownerUid") != owner.uid ||
                slot.data?.keys != setOf("ownerUid", "createdAt", "recipe") ||
                slotReceiptId(slot.id, timestamp) !in jobIds
            ) return null
        }
        val ownerKey = sha256(owner.uid)
        val jobs = db.collection("expertV2TrustedJobs")
        val liveJobs = mutableListOf<Pair<DocumentReference, String>>()
        for (suffix in jobIds) {
            val row = tx.get(jobs.document("$ownerKey-$suffix"))
            if (!row.exists()) continue
            val status = row.getString("status") ?: return null
            if (row.getString("owner") != ownerKey || status !in ACTIVE_STATUS ||
                row.contains("erasureOperation") || row.contains("erasurePriorStatus")
            ) return null
            liveJobs += row.reference to status
        }
        return Plan(revision, present.map { it.reference }, liveJobs)
    }

    fun apply(tx: Transaction, owner: SparkErasureOwner, plan: Plan) {
        plan.liveSlots.forEach { tx.delete(it) }
        plan.liveJobs.forEach { (ref, originalStatus) ->
            tx.update(ref, mapOf(
                "status" to "erasing",
                "erasureOperation" to owner.operation,
                "erasurePriorStatus" to originalStatus,
            ))
        }
    }

    private fun slotReceiptId(slot: String, created: Timestamp): String =
        sha256("$slot:${Instant.ofEpochSecond(created.seconds, created.nanoseconds.toLong())}")

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.US_ASCII))
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    private fun canonicalList(raw: Any?, check: (String) -> Boolean): List<String>? {
        if (raw !is List<*> || raw.size > 1) return null
        val values = raw.map { it as? String ?: return null }
        return values.takeIf { it == it.distinct().sorted() && it.all(check) }
    }

    private companion object {
        val HEX = Regex("[a-f0-9]{64}")
        val SLOT = Regex("(?:[1-9]|10)")
        val ACTIVE_STATUS = setOf("queued", "claimed", "ready", "published")
        val PROOF_KEYS = setOf("schema", "uid", "createdAtMs", "operation", "revision", "state", "slots", "jobIds")
    }
}
