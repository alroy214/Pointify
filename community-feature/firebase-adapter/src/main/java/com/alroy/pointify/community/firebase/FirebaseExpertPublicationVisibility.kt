package com.alroy.pointify.community.firebase

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.security.MessageDigest
import kotlinx.coroutines.tasks.await

/** Exact canonical media, bound to the current verified Firebase Preview session. */
class FirebaseExpertPublicationVisibility internal constructor(
    private val db: FirebaseFirestore,
    private val uid: String,
    private val current: () -> Boolean
) {
    private val ownerKey = expertVisibilityHash(uid)

    suspend fun isHidden(job: String, publication: String, digest: String): Boolean {
        val id = reviewedId(job, publication, digest)
        val ref = db.collection("expertV2PublicMedia").document(id)
        val snapshot = ref.get(Source.SERVER).await()
        check(current())
        return snapshot.hidden(digest)
    }

    suspend fun setHidden(
        job: String,
        publication: String,
        digest: String,
        expectedHidden: Boolean,
        hidden: Boolean
    ): Boolean {
        require(expectedHidden != hidden)
        val id = reviewedId(job, publication, digest)
        val ref = db.collection("expertV2PublicMedia").document(id)
        db.runTransaction { tx ->
            check(current())
            val before = tx.get(ref).hidden(digest)
            check(before == expectedHidden)
            tx.update(ref, "publicationVisibility", if (hidden) "hidden" else "visible")
            Unit
        }.await()
        return isHidden(job, publication, digest).also { check(it == hidden) }
    }

    private fun reviewedId(job: String, publication: String, digest: String): String {
        check(current())
        require(expertVisibilityId.matches(digest))
        require(matchesExpertVisibilityReceipt(ownerKey, job, publication))
        return publication
    }

    private fun DocumentSnapshot.hidden(digest: String): Boolean {
        check(exists() && getString("ownerKey") == ownerKey)
        check(getString("status") == "published" && getString("sha256") == digest)
        return when (get("publicationVisibility")) {
            null -> {
                check(!contains("publicationVisibility"))
                false
            }
            "visible" -> false
            "hidden" -> true
            else -> error("Unknown publication visibility")
        }
    }
}

private val expertVisibilityId = Regex("[a-f0-9]{64}")

internal fun matchesExpertVisibilityReceipt(
    ownerKey: String,
    job: String,
    publication: String
): Boolean = expertVisibilityId.matches(ownerKey) && expertVisibilityId.matches(job) &&
    publication == expertVisibilityHash("$ownerKey-$job")

internal fun expertVisibilityHash(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
