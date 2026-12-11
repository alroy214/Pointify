package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityExpertMedia
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.OwnPublicationsRepository
import java.security.SecureRandom

/** Session-bound controls for the explicitly enabled Preview-only Expert pilot. */
class ExpertPreviewPublisher internal constructor(
    private val owned: OwnPublicationsRepository,
    private val flow: CanonicalExpertPublishFlow,
    private val onPublished: () -> Unit
) {
    private val seeds = SecureRandom()

    suspend fun availableSlots(): List<Int> {
        val taken = owned.loadOwnPublications().map { it.slot }.toSet()
        return (1..10).filterNot(taken::contains)
    }

    suspend fun generate(
        slot: Int,
        subject: ExpertPreviewSubject,
        animated: Boolean
    ): ExpertPreviewReview {
        val recipe =
            ExpertPublishRecipe(subject.recipeId, animated, seeds.nextInt().toUInt().toLong())
        val placeholder = CommunityPointer("Arrow", -1, -16777216, 32.0, 1.5, 1.0, 0.5, 0.5)
        return ExpertPreviewReview(
            flow.generateForReview(slot, CommunityCategory.OTHER, placeholder, recipe)
        )
    }

    suspend fun confirm(
        review: ExpertPreviewReview,
        exactReviewedMedia: CommunityExpertMedia
    ): String = flow.confirmPublication(review.receipt, exactReviewedMedia).also { onPublished() }
}

enum class ExpertPreviewSubject(internal val recipeId: Int) {
    DRAGON(1),
    PENCIL(2),
    RING(3),
    PENGUIN(4)
}

class ExpertPreviewReview internal constructor(internal val receipt: ExpertPublishReview) {
    val media: CommunityExpertMedia get() = receipt.media
}
