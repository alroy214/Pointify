package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class CommunityTransferUi(
    val busy: Boolean = false,
    val sources: List<LocalPublicationSource> = emptyList(),
    val choosingSource: Boolean = false,
    val reviewedRequest: PublicationRequest? = null,
    val freeSlots: List<Int> = emptyList(),
    val reviewRequired: PublicationOutcome.NeedsReview? = null,
    val publications: List<OwnPublication>? = null,
    val failure: CommunityFailure? = null
)

/** Session-scoped host actions. Never retry an ambiguous write automatically. */
class CommunityTransferController(
    private val gallery: CommunityViewModel,
    private val studio: CommunityStudioBridge,
    private val remote: CommunityTransferRepository,
    private val own: OwnPublicationsRepository,
    private val onPublicationsChanged: () -> Unit = {},
    private val trustedExpert: TrustedExpertMediaPublication? = null
) : ViewModel() {
    private val coordinator = PublicationCoordinator(studio, remote, trustedExpert)
    private val mutable = MutableStateFlow(CommunityTransferUi())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var closed = false

    private fun currentRequest(): PublicationRequest? =
        gallery.state.value.takeIf { it.screen == CommunityScreen.PUBLISH }
            ?.let { publicationRequest(it.publication) }

    private fun action(operation: suspend () -> Unit) {
        if (closed || mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, failure = null)
        job = viewModelScope.launch {
            try {
                operation()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!closed) mutable.value = mutable.value.copy(failure = communityFailure(e))
            } finally {
                if (!closed) mutable.value = mutable.value.copy(busy = false)
            }
        }
    }

    fun chooseSource() {
        if (closed || gallery.state.value.screen != CommunityScreen.PUBLISH ||
            mutable.value.reviewRequired != null
        ) {
            return
        }
        action {
            val sources = studio.listSources()
            if (!closed && gallery.state.value.screen == CommunityScreen.PUBLISH) {
                mutable.value = mutable.value.copy(
                    sources = sources,
                    choosingSource = true,
                    reviewedRequest = null,
                    freeSlots = emptyList()
                )
            }
        }
    }

    fun selectSource(id: String) {
        val ui = mutable.value
        if (closed || ui.busy || !ui.choosingSource ||
            gallery.state.value.screen != CommunityScreen.PUBLISH
        ) {
            return
        }
        val source = ui.sources.singleOrNull { it.id == id } ?: return
        val draft = gallery.state.value.publication
        gallery.publication(
            draft.copy(
                source = source,
                title = "Pointer",
                description = "",
                confirmedPublic = false
            )
        )
        mutable.value = ui.copy(
            sources = emptyList(),
            choosingSource = false,
            reviewedRequest = null,
            freeSlots = emptyList()
        )
    }

    fun preparePublication(request: PublicationRequest) {
        if (closed || request != currentRequest() || mutable.value.reviewRequired != null) return
        if (gallery.state.value.publication.source?.expertReview != null && trustedExpert == null) {
            mutable.value =
                mutable.value.copy(failure = CommunityFailure.EXPERT_PUBLICATION_UNAVAILABLE)
            return
        }
        action {
            mutable.value = mutable.value.copy(reviewedRequest = null, freeSlots = emptyList())
            if (gallery.state.value.publication.source?.expertReview != null &&
                trustedExpert?.requiresFixedSlot == true
            ) {
                val fixed = trustedExpert.fixedSlot()
                if (!closed && request == currentRequest()) {
                    mutable.value = mutable.value.copy(
                        reviewedRequest = request,
                        freeSlots = listOfNotNull(fixed),
                        failure = if (fixed ==
                            null
                        ) {
                            CommunityFailure.EXPERT_PUBLICATION_UNAVAILABLE
                        } else {
                            null
                        }
                    )
                }
                return@action
            }
            val items = readPublications()
            if (!closed && request == currentRequest()) {
                mutable.value = mutable.value.copy(
                    reviewedRequest = request,
                    publications = items,
                    freeSlots = (1..10).filter { slot ->
                        items.none {
                            it.slot ==
                                slot
                        }
                    }
                )
            }
        }
    }

    fun confirmPublication(slot: Int) {
        val ui = mutable.value
        val request = ui.reviewedRequest ?: return
        if (closed || ui.busy || ui.reviewRequired != null || slot !in ui.freeSlots ||
            request != currentRequest()
        ) {
            return
        }
        val draft = gallery.state.value.publication
        action {
            mutable.value = mutable.value.copy(reviewedRequest = null, freeSlots = emptyList())
            val outcome = coordinator.publish(slot, draft)
            if (!closed) {
                when (outcome) {
                    is PublicationOutcome.Published -> {
                        onPublicationsChanged()
                        gallery.refresh()
                        mutable.value = mutable.value.copy(publications = null)
                    }
                    PublicationOutcome.ImageNotAllowed -> {
                        mutable.value =
                            mutable.value.copy(failure = CommunityFailure.IMAGE_NOT_ALLOWED)
                    }
                    PublicationOutcome.ExpertPublicationUnavailable -> {
                        mutable.value = mutable.value.copy(
                            failure = CommunityFailure.EXPERT_PUBLICATION_UNAVAILABLE
                        )
                    }
                    is PublicationOutcome.NeedsReview -> {
                        mutable.value =
                            mutable.value.copy(reviewRequired = outcome, publications = null)
                        // A fresh server read and a new confirmation are required before another write.
                        gallery.publication(draft.copy(confirmedPublic = false))
                    }
                }
            }
        }
    }

    /** Only the explicit Studio Share action enters here. Never retry an ambiguous write. */
    suspend fun publishExplicitOwnedShape(
        source: LocalPublicationSource,
        beforeWrite: suspend () -> Unit = {}
    ): PublicationOutcome.Published {
        check(!closed && !mutable.value.busy && gallery.canInteract)
        require(source.id.startsWith("studio:") && source.expertReview == null)
        mutable.value = mutable.value.copy(busy = true, failure = null)
        return try {
            val items = readPublications()
            check(!closed && gallery.canInteract)
            val slot = (1..10).firstOrNull { candidate -> items.none { it.slot == candidate } }
                ?: throw CommunityOperationException(
                    CommunityFailure.CAPACITY,
                    IllegalStateException("No publication slot")
                )
            val draft = PublicationDraft(source = source, title = "Pointer", confirmedPublic = true)
            beforeWrite()
            val outcome = coordinator.publish(slot, draft, receipt = true)
            check(!closed)
            when (outcome) {
                is PublicationOutcome.Published -> {
                    onPublicationsChanged()
                    gallery.refresh()
                    mutable.value = mutable.value.copy(publications = null)
                    outcome
                }
                is PublicationOutcome.NeedsReview -> {
                    mutable.value =
                        mutable.value.copy(reviewRequired = outcome, publications = null)
                    error("Check My Designs before another publication")
                }
                else -> error("The selected design could not be published")
            }
        } finally {
            if (!closed) mutable.value = mutable.value.copy(busy = false)
        }
    }

    /** Acknowledged create-only Studio upload, never a generic owner hide. */
    suspend fun cancelConfirmedPublication(
        publication: PublicationOutcome.Published,
        generationMs: Long
    ): Boolean {
        check(!closed && gallery.canInteract)
        val incarnation = publication.incarnation ?: return false
        if (!remote.hideNewPublication(publication.id, incarnation, generationMs)) return false
        check(!closed)
        onPublicationsChanged()
        gallery.refresh()
        mutable.value = mutable.value.copy(publications = null)
        return true
    }

    fun refreshPublications() = action {
        mutable.value = mutable.value.copy(publications = null)
        val items = readPublications()
        if (!closed) mutable.value = mutable.value.copy(publications = items)
    }

    fun acknowledgeReview() {
        val ui = mutable.value
        if (closed || ui.busy || ui.reviewRequired == null || ui.publications == null) return
        mutable.value =
            ui.copy(reviewRequired = null, reviewedRequest = null, freeSlots = emptyList())
        onPublicationsChanged()
    }

    suspend fun downloadForFavorite(id: String): DownloadedDesign {
        check(!closed)
        val design = remote.downloadPublished(id)
        check(!closed && design.id == id)
        return design
    }

    fun preview(id: String) {
        if (closed || gallery.state.value.screen != CommunityScreen.DETAILS ||
            selectedDesign(gallery.state.value.gallery)?.id != id
        ) {
            return
        }
        val expert = gallery.state.value.collection == CatalogCollection.EXPERT
        action { coordinator.preview(id, expert) }
    }

    fun cancelSelection() {
        if (closed || mutable.value.busy) return
        mutable.value = mutable.value.copy(
            sources = emptyList(),
            choosingSource = false,
            reviewedRequest = null,
            freeSlots = emptyList()
        )
    }

    fun dismissFailure() {
        if (!closed && !mutable.value.busy) mutable.value = mutable.value.copy(failure = null)
    }

    fun close() {
        if (closed) return
        closed = true
        job?.cancel()
        mutable.value = CommunityTransferUi()
    }

    private suspend fun readPublications(): List<OwnPublication> =
        own.loadOwnPublications().also { items ->
            require(
                items.size <= 10 && items.map { it.slot }.distinct().size == items.size &&
                    items.map { it.id }.distinct().size == items.size
            )
        }
}
