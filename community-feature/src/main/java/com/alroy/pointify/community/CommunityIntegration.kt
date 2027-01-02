package com.alroy.pointify.community

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class PublicationStatus { DRAFT, PUBLISHED, HIDDEN }
data class OwnPublication(
    val id: String,
    val slot: Int,
    val title: String,
    val status: PublicationStatus,
    val thumbnail: CommunityPointer? = null,
    val canRestore: Boolean = false,
    val draftPublishRevision: String? = null,
    val incarnation: String? = null,
    val sourceRevision: String? = null,
) {
    init { require(id.isNotBlank() && slot in 1..10 && title.isNotBlank()) }
}

interface OwnPublicationsRepository {
    suspend fun loadOwnPublications(): List<OwnPublication>
    suspend fun hideOwnDesign(id: String)
    suspend fun changeExactLocalVisibility(
        id: String, incarnation: String, generationMs: Long, revision: String, restore: Boolean,
    ) {
        throw CommunityOperationException(CommunityFailure.ACCESS, IllegalStateException("Exact visibility unavailable"))
    }
    suspend fun publishOwnDraft(id: String, revision: String) {
        throw CommunityOperationException(CommunityFailure.ACCESS, IllegalStateException("Publish unavailable"))
    }
    suspend fun restoreOwnDesign(id: String) {
        throw CommunityOperationException(CommunityFailure.ACCESS, IllegalStateException("Restore unavailable"))
    }
}

/** Explicit adapter boundary to the existing local studio. Never applies a pointer automatically. */
interface CommunityStudioBridge {
    suspend fun listSources(): List<LocalPublicationSource>
    /** The private avatar picker is independent from publication eligibility. */
    suspend fun listAvatarSources(): List<LocalPublicationSource> = listSources()
    suspend fun resolveAvatarSource(sourceId: String): CommunityDesignPayload =
        resolveReviewedSource(sourceId)
    /** Must resolve current source, verify the user's reviewed revision, normalize and validate its icon. */
    suspend fun resolveReviewedSource(sourceId: String): CommunityDesignPayload
    suspend fun saveOwnExpertPublication(sourceId: String, payload: CommunityDesignPayload) {
        error("Local Expert design storage is unavailable")
    }
    /** Opens a local preview only. The host must validate again before any later explicit save/apply. */
    suspend fun openValidatedPreview(design: DownloadedDesign)
}

enum class TransferStage { RESOLVE, CREATE_DRAFT, PUBLISH, EXPERT_SUBMIT }
sealed interface PublicationOutcome {
    data class Published(val id: String, val incarnation: String? = null) : PublicationOutcome
    data object ImageNotAllowed : PublicationOutcome
    data object ExpertPublicationUnavailable : PublicationOutcome
    /** A failed request may have committed. Refresh My designs before doing anything else. */
    data class NeedsReview(val slot: Int, val knownDraftId: String?, val stage: TransferStage) : PublicationOutcome
}

class PublicationCoordinator(
    private val studio: CommunityStudioBridge,
    private val remote: CommunityTransferRepository,
    private val trustedExpert: TrustedExpertMediaPublication? = null,
) {
    suspend fun publish(
        slot: Int,
        draft: PublicationDraft,
        receipt: Boolean = false,
    ): PublicationOutcome {
        require(slot in 1..10)
        val request = requireNotNull(publicationRequest(draft))
        var stage = TransferStage.RESOLVE
        var id: String? = null
        return try {
            val payload = studio.resolveReviewedSource(request.sourceId)
            currentCoroutineContext().ensureActive()
            // Legacy and imported image bytes never pass the publish boundary.
            if (payload.hasCustomImage) return PublicationOutcome.ImageNotAllowed
            val publicMetadata = request.copy(title = "Pointer", description = "")
            val reviewed = draft.source?.expertReview
            val media = payload.expertMedia
            if (media?.mime == "image/gif") return PublicationOutcome.ImageNotAllowed
            if (reviewed != null || media != null) {
                if (reviewed == null || media == null || !reviewed.matches(media)) {
                    return PublicationOutcome.NeedsReview(slot, null, TransferStage.RESOLVE)
                }
                val trusted = trustedExpert ?: return PublicationOutcome.ExpertPublicationUnavailable
                studio.saveOwnExpertPublication(request.sourceId, payload)
                currentCoroutineContext().ensureActive()
                stage = TransferStage.EXPERT_SUBMIT
                val published = trusted.publish(slot, publicMetadata.category, payload.pointer, media)
                currentCoroutineContext().ensureActive()
                require(published.isNotBlank())
                return PublicationOutcome.Published(published)
            }
            stage = TransferStage.CREATE_DRAFT
            val created = remote.createDraft(slot, publicMetadata, payload)
            id = created
            currentCoroutineContext().ensureActive()
            stage = TransferStage.PUBLISH
            val incarnation = if (receipt) {
                remote.publishDraftWithIncarnation(created, payload.pointer)
            } else {
                remote.publishDraft(created)
                null
            }
            currentCoroutineContext().ensureActive()
            PublicationOutcome.Published(created, incarnation)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            PublicationOutcome.NeedsReview(slot,id,stage)
        }
    }
    suspend fun preview(id: String, expert: Boolean = false) {
        val design = if (expert) remote.downloadPublishedExpert(id) else remote.downloadPublished(id)
        currentCoroutineContext().ensureActive()
        require(design.id == id)
        studio.openValidatedPreview(design)
    }
}

enum class CommunityFailure { CONNECTION, ACCESS, CAPACITY, IMAGE_NOT_ALLOWED, EXPERT_PUBLICATION_UNAVAILABLE, UNKNOWN }
class CommunityOperationException(val failure: CommunityFailure, cause: Throwable) : Exception(cause)
fun communityFailure(error: Exception): CommunityFailure =
    (error as? CommunityOperationException)?.failure ?: CommunityFailure.UNKNOWN
