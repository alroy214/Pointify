package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityVisibilityReview
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await

/** Firebase Preview vector-only companion for the owner visibility rules. Does not handle Expert media or account erasure. */
internal class FirebaseVectorAccountVisibility(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val expectedUid: String,
    private val current: () -> Boolean,
) {
    private fun review(marker: DocumentSnapshot): CommunityVisibilityReview {
        if (!marker.exists()) return CommunityVisibilityReview(false, "firebase-vector-absent")
        val stamp = checkNotNull(marker.getTimestamp("updatedAt"))
        val state = checkNotNull(marker.getString("state"))
        check(state == "visible" || state == "hidden")
        return CommunityVisibilityReview(state == "hidden", "firebase-vector-${stamp.seconds}-${stamp.nanoseconds}")
    }

    suspend fun load(): CommunityVisibilityReview {
        val user = requireNotNull(auth.currentUser)
        require(user.uid == expectedUid && user.isEmailVerified && current())
        val marker = db.collection("communityVectorOwnerVisibility").document(user.uid).get(Source.SERVER).await()
        check(current() && auth.currentUser?.uid == user.uid)
        return review(marker)
    }

    suspend fun setHidden(expected: CommunityVisibilityReview, hidden: Boolean): Boolean {
        val user = requireNotNull(auth.currentUser)
        require(user.uid == expectedUid && user.isEmailVerified && current())
        val uid = user.uid
        val marker = db.collection("communityVectorOwnerVisibility").document(uid)
        val refs = (1..10).map { slot -> db.collection("designs").document("${uid}_$slot") }
        val before = if (hidden) "visible" else "hidden"
        val after = if (hidden) "hidden" else "visible"
        val fromStatus = if (hidden) "published" else "account_hidden"
        val toStatus = if (hidden) "account_hidden" else "published"
        val accepted = db.runTransaction { tx ->
            check(current() && auth.currentUser?.uid == uid)
            val markerSnapshot = tx.get(marker)
            val live = review(markerSnapshot)
            if (live != expected) return@runTransaction false
            val state = if (live.hidden) "hidden" else "visible"
            val slots = refs.map { ref -> tx.get(ref) }
            slots.filter { it.exists() }.forEach { row ->
                check(row.getString("ownerUid") == uid)
                check(row.getString("status") in setOf("draft", "published", "hidden", "account_hidden"))
            }
            if (state == after) {
                check(slots.none { it.exists() && it.getString("status") == fromStatus })
                return@runTransaction true
            }
            check(state == before)
            check(current() && auth.currentUser?.uid == uid)
            tx.set(marker, mapOf("state" to after, "updatedAt" to FieldValue.serverTimestamp()))
            slots.filter { it.exists() && it.getString("status") == fromStatus }.forEach { row ->
                tx.update(row.reference, mapOf("status" to toStatus, "updatedAt" to FieldValue.serverTimestamp()))
            }
            true
        }.await()
        check(current() && auth.currentUser?.uid == uid)
        return accepted
    }
}
