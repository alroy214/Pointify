package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityDesignPayload
import com.alroy.pointify.community.CommunityExpertMedia
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.CommunityTransferRepository
import com.alroy.pointify.community.PublicationRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Generation leaves the profile private. Publish is a distinct, explicit review action. */
internal class CanonicalExpertPublishFlow(
    private val drafts: CommunityTransferRepository,
    private val requestReview: suspend (Int, ExpertPublishRecipe) -> ExpertPublishReview,
    private val publishReview: suspend (ExpertPublishReview, CommunityExpertMedia) -> String,
) {
    suspend fun generateForReview(
        slot: Int,
        category: CommunityCategory,
        pointer: CommunityPointer,
        recipe: ExpertPublishRecipe,
    ): ExpertPublishReview {
        require(slot in 1..10 && !recipe.animated)
        // No file, source name, arbitrary caption or image bytes are sent with the private draft.
        val metadata = PublicationRequest("pointify-expert-recipe", "Pointer", "", category)
        val draft = drafts.createDraft(slot, metadata, CommunityDesignPayload(pointer, null))
        currentCoroutineContext().ensureActive()
        val review = requestReview(slot, recipe)
        require(review.designId == draft)
        return review
    }

    suspend fun confirmPublication(
        review: ExpertPublishReview,
        exactReviewedMedia: CommunityExpertMedia,
    ): String {
        require(review.media.mime == "image/png" && review.media.matches(exactReviewedMedia))
        currentCoroutineContext().ensureActive()
        return publishReview(review, exactReviewedMedia).also { require(it == review.designId) }
    }
}
