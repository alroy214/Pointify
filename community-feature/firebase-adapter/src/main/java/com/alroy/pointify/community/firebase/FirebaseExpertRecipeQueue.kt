package com.alroy.pointify.community.firebase

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await

/** Fixed V2 renderer input. There is no caption, file, or URI in this boundary. */
class ExpertRecipeSubmission(tokenIds: LongArray, val seed: Long, val animated: Boolean) {
    private val tokens = tokenIds.toList()

    init {
        require(seed in 0..0xffff_ffffL && tokens.size == 12 && tokens.first() in 3L..10_946L)
        val firstPad = tokens.indexOf(0L).let { if (it < 0) tokens.size else it }
        require(tokens.take(firstPad).all { it in 3L..10_946L })
        require(tokens.drop(firstPad).all { it == 0L })
    }

    internal fun fields(): Map<String, Any> = mapOf(
        "version" to 2L,
        "model" to 1L,
        "tokenIds" to tokens.toList(),
        "seed" to seed,
        "format" to if (animated) 1L else 0L,
        "motion" to if (animated) 1L else 0L,
        "hotX" to 9L,
        "hotY" to 9L
    )
}

@ConsistentCopyVisibility
data class SubmittedExpertSlot internal constructor(val slot: Int, val ownerUid: String)

/** Submission is not publication; the worker controls render, review and public writes. */
internal class FirebaseExpertRecipeQueue(private val db: FirebaseFirestore) {
    suspend fun submit(
        uid: String,
        recipe: ExpertRecipeSubmission,
        stillOwner: () -> Boolean
    ): Int {
        require(!recipe.animated)
        requireLiveFirestore(db)
        val fields = recipe.fields()
        val slots = db.collection("expertRecipeRequests").document(uid).collection("slots")
        return db.runTransaction { tx ->
            check(stillOwner()) { "Community account changed" }
            val existing = (1..10).map { slot -> tx.get(slots.document(slot.toString())) }
            val repeatIndex = existing.indexOfFirst { it.get("recipe") == fields }
            if (repeatIndex >= 0) return@runTransaction repeatIndex + 1
            val freeIndex = existing.indexOfFirst { !it.exists() }
            check(freeIndex >= 0) { "Expert recipe queue is full" }
            check(stillOwner()) { "Community account changed" }
            tx.set(
                existing[freeIndex].reference,
                mapOf(
                    "ownerUid" to uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "recipe" to fields
                )
            )
            freeIndex + 1
        }.await()
    }
}
