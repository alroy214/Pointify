package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityVisibilityReview
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import java.security.MessageDigest
import kotlinx.coroutines.tasks.await

/** Atomically updates regular publications and the owner marker read by hosted Expert. */
internal class FirebaseVectorAccountVisibility(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val expectedUid: String,
    private val current: () -> Boolean,
) {
    private val vector = db.collection("communityVectorOwnerVisibility").document(expectedUid)
    private val expert = db.collection("communityAccountVisibility").document(ownerKey(expectedUid))
    private val refs = (1..10).map { slot -> db.collection("designs").document("${expectedUid}_$slot") }

    private fun state(marker: DocumentSnapshot): String {
        if (!marker.exists()) return "visible"
        return checkNotNull(marker.getString("state")).also { check(it == "visible" || it == "hidden") }
    }

    private fun revision(marker: DocumentSnapshot): String {
        if (!marker.exists()) return "absent"
        val stamp = checkNotNull(marker.getTimestamp("updatedAt"))
        return "${stamp.seconds}-${stamp.nanoseconds}"
    }

    private fun review(vectorSnapshot: DocumentSnapshot, expertSnapshot: DocumentSnapshot): CommunityVisibilityReview {
        val vectorState = state(vectorSnapshot)
        val expertState = state(expertSnapshot)
        check(!expertSnapshot.exists() || expertState == vectorState)
        // An account hidden by an older app still needs explicit consent to hide Expert.
        return CommunityVisibilityReview(
            vectorState == "hidden" && expertState == "hidden",
            "firebase-account-${revision(vectorSnapshot)}-${revision(expertSnapshot)}",
        )
    }

    private fun checkAccount() {
        val user = requireNotNull(auth.currentUser)
        check(user.uid == expectedUid && user.isEmailVerified && current())
    }

    suspend fun load(): CommunityVisibilityReview {
        checkAccount()
        val vectorSnapshot = vector.get(Source.SERVER).await()
        val expertSnapshot = expert.get(Source.SERVER).await()
        checkAccount()
        return review(vectorSnapshot, expertSnapshot)
    }

    suspend fun setHidden(expected: CommunityVisibilityReview, hidden: Boolean): Boolean {
        checkAccount()
        val after = if (hidden) "hidden" else "visible"
        val fromStatus = if (hidden) "published" else "account_hidden"
        val toStatus = if (hidden) "account_hidden" else "published"
        val accepted = db.runTransaction { tx ->
            checkAccount()
            val vectorSnapshot = tx.get(vector)
            val expertSnapshot = tx.get(expert)
            if (review(vectorSnapshot, expertSnapshot) != expected) return@runTransaction false
            val slots = refs.map { ref -> tx.get(ref) }.filter { it.exists() }
            slots.forEach { row ->
                check(row.getString("ownerUid") == expectedUid)
                check(row.getString("status") in setOf("draft", "published", "hidden", "account_hidden"))
            }
            val vectorAlreadyMatches = state(vectorSnapshot) == after
            if (vectorAlreadyMatches) check(slots.none { it.getString("status") == fromStatus })
            checkAccount()
            if (vectorAlreadyMatches && state(expertSnapshot) == after) return@runTransaction true
            val fields = mapOf("state" to after, "updatedAt" to FieldValue.serverTimestamp())
            // Upgrade a legacy Shapes-only hide with the same timestamp on both markers.
            val legacyHide = vectorAlreadyMatches && hidden && !expertSnapshot.exists()
            if (!vectorAlreadyMatches || legacyHide) tx.set(vector, fields)
            if (!vectorAlreadyMatches) {
                slots.filter { it.getString("status") == fromStatus }
                    .forEach { row -> tx.update(row.reference, fields - "state" + ("status" to toStatus)) }
            }
            tx.set(expert, fields + ("source" to "firebase-owner-visibility"))
            true
        }.await()
        checkAccount()
        return accepted
    }

    private fun ownerKey(uid: String): String = MessageDigest.getInstance("SHA-256")
        .digest(uid.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
}
