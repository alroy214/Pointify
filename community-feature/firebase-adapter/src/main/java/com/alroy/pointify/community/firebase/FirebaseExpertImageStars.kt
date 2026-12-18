package com.alroy.pointify.community.firebase

import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await

/** Exact trusted V2 media only; Firestore Rules independently verify the target. */
class FirebaseExpertImageStars internal constructor(
    private val db: FirebaseFirestore,
    private val uid: String,
    private val current: () -> Boolean
) {
    suspend fun read(item: ExpertGuestRecipe): ExpertImageStarState = state(item, null)

    suspend fun set(item: ExpertGuestRecipe, starred: Boolean): ExpertImageStarState =
        state(item, starred)

    private suspend fun state(item: ExpertGuestRecipe, desired: Boolean?): ExpertImageStarState {
        require(item.mime == "image/png")
        require(knownHash.matches(item.id) && knownHash.matches(item.digest))
        check(current())
        val aggregate = db.collection("expertV2Ratings").document(item.id)
        val star = aggregate.collection("stars").document(uid)
        return db.runTransaction { tx ->
            check(current())
            val before = tx.get(aggregate)
            val own = tx.get(star)
            val count = before.countFor(item.digest)
            if (own.exists()) {
                check(
                    own.getString("actorUid") == uid && own.getString("mediaSha256") == item.digest
                )
            }
            val result = expertImageStarTransition(count, own.exists(), desired)
            if (result.starred != own.exists()) {
                if (result.starred) {
                    tx.set(
                        star,
                        mapOf(
                            "mediaSha256" to item.digest,
                            "actorUid" to uid,
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                    )
                } else {
                    tx.delete(star)
                }
                tx.set(aggregate, mapOf("mediaSha256" to item.digest, "rating" to result.count))
            }
            result
        }.await().also { check(current()) }
    }
}

data class ExpertImageStarState(val count: Int, val starred: Boolean)

private val knownHash = Regex("[0-9a-f]{64}")

private fun DocumentSnapshot.countFor(digest: String): Int {
    if (!exists()) return 0
    check(getString("mediaSha256") == digest)
    val count = checkNotNull(getLong("rating"))
    check(count in 0..Int.MAX_VALUE.toLong())
    return count.toInt()
}

internal fun expertImageStarTransition(
    count: Int,
    currentlyStarred: Boolean,
    desired: Boolean?
): ExpertImageStarState {
    check(count >= 0 && (!currentlyStarred || count > 0))
    val next = desired ?: currentlyStarred
    val adjusted = count.toLong() + if (next == currentlyStarred) {
        0
    } else if (next) {
        1
    } else {
        -1
    }
    check(adjusted in 0..Int.MAX_VALUE.toLong())
    return ExpertImageStarState(adjusted.toInt(), next)
}
