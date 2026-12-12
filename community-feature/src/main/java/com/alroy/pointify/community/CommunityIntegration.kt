package com.alroy.pointify.community

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class PublicationStatus { DRAFT, PUBLISHED, HIDDEN }
data class OwnPublication(val id: String, val slot: Int, val title: String, val status: PublicationStatus) {
    init { require(id.isNotBlank() && slot in 1..10 && title.isNotBlank()) }
}

interface OwnPublicationsRepository {
    suspend fun loadOwnPublications(): List<OwnPublication>
    suspend fun hideOwnDesign(id: String)
}

/** Explicit adapter boundary to the existing local studio. Never applies a pointer automatically. */
interface CommunityStudioBridge {
    suspend fun listSources(): List<LocalPublicationSource>
    /** Must resolve current source, verify the user's reviewed revision, normalize and validate its icon. */
    suspend fun resolveReviewedSource(sourceId: String): CommunityDesignPayload
    /** Opens a local preview only. The host must validate again before any later explicit save/apply. */
    suspend fun openValidatedPreview(design: DownloadedDesign)
}

enum class TransferStage { RESOLVE, CREATE_DRAFT, UPLOAD_ICON, PUBLISH }
sealed interface PublicationOutcome {
    data class Published(val id: String) : PublicationOutcome
    /** A failed request may have committed. Refresh My designs before doing anything else. */
    data class NeedsReview(val slot: Int, val knownDraftId: String?, val stage: TransferStage) : PublicationOutcome
}

class PublicationCoordinator(
    private val studio: CommunityStudioBridge,
    private val remote: CommunityTransferRepository,
) {
    suspend fun publish(slot: Int, draft: PublicationDraft): PublicationOutcome {
        require(slot in 1..10)
        val request = requireNotNull(publicationRequest(draft))
        var stage = TransferStage.RESOLVE
        var id: String? = null
        return try {
            val payload = studio.resolveReviewedSource(request.sourceId)
            currentCoroutineContext().ensureActive()
            stage = TransferStage.CREATE_DRAFT
            val created = remote.createDraft(slot,request,payload)
            id = created
            currentCoroutineContext().ensureActive()
            payload.imageCopy()?.let {
                stage = TransferStage.UPLOAD_ICON
                remote.uploadDraftIcon(created,it)
            }
            currentCoroutineContext().ensureActive()
            stage = TransferStage.PUBLISH
            remote.publishDraft(created)
            currentCoroutineContext().ensureActive()
            PublicationOutcome.Published(created)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            PublicationOutcome.NeedsReview(slot,id,stage)
        }
    }
    suspend fun preview(id: String) {
        val design = remote.downloadPublished(id)
        currentCoroutineContext().ensureActive()
        require(design.id == id)
        studio.openValidatedPreview(design)
    }
}

enum class CommunityFailure { CONNECTION, ACCESS, CAPACITY, UNKNOWN }
class CommunityOperationException(val failure: CommunityFailure, cause: Throwable) : Exception(cause)
fun communityFailure(error: Exception): CommunityFailure =
    (error as? CommunityOperationException)?.failure ?: CommunityFailure.UNKNOWN
