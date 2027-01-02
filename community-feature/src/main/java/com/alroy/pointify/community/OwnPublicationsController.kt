package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class OwnGalleryDelivery { Unknown, Pending, Accepted }

data class OwnGalleryDeliveryFeedback(val id: String, val incarnation: String, val status: OwnGalleryDelivery)

data class OwnPublicationsState(
    val items: List<OwnPublication> = emptyList(),
    val busy: Boolean = false,
    val failure: CommunityFailure? = null,
    val loaded: Boolean = false,
    val publishingId: String? = null,
    val galleryDelivery: OwnGalleryDeliveryFeedback? = null,
)

class OwnPublicationsController(
    private val repository: OwnPublicationsRepository,
    val expertCatalog: OwnExpertCatalogController? = null,
    val expertCatalogExpected: Boolean = false,
    private val recoverRegularGallery: (suspend (OwnPublication) -> OwnGalleryDelivery)? = null,
) : ViewModel() {
    private val mutable = MutableStateFlow(OwnPublicationsState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private var revision = 0L
    private var closed = false
    private var refreshPending = false
    private var profileVisible = false
    private var libraryVisible = false

    fun setProfileVisible(value: Boolean) { profileVisible = value }
    fun setLibraryVisible(value: Boolean) { libraryVisible = value }

    /** One session-fenced foreground read, independent of presentation of the initial load. */
    suspend fun reconcileVisible() {
        if (closed || (!profileVisible && !libraryVisible)) return
        val before = mutable.value
        val generation = revision
        if (before.loaded && !before.busy && before.failure == null) {
            try {
                val items = repository.loadOwnPublications()
                require(items.size <= 10 && items.map { it.slot }.distinct().size == items.size)
                if (!closed && generation == revision && (profileVisible || libraryVisible)) {
                    val current = mutable.value
                    mutable.value = current.copy(items = items.sortedBy { it.slot },
                        galleryDelivery = current.galleryDelivery?.takeIf { receipt ->
                            items.any { it.id == receipt.id && it.incarnation == receipt.incarnation }
                        })
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (!closed && generation == revision && (profileVisible || libraryVisible)) {
                    mutable.value = OwnPublicationsState(failure = communityFailure(e))
                }
            }
        }
        if (!closed && profileVisible) expertCatalog?.reconcileVisible { !closed && profileVisible }
    }

    fun ensureLoaded(refreshOnEntry: Boolean = false) {
        if (!mutable.value.loaded || refreshOnEntry) refresh()
    }

    fun refresh() {
        refreshRegular()
        expertCatalog?.refresh()
    }

    private fun refreshRegular() = launchAction { repository.loadOwnPublications() }

    /** Explicit read for a revision-bound local label; never reads from a cached controller snapshot. */
    suspend fun readForLocalLink(id: String): OwnPublication? {
        check(!closed)
        val item = repository.loadOwnPublications().singleOrNull { it.id == id }
        check(!closed)
        return item
    }

    /** Exact owner receipt and revision, with an authoritative read after the mutation. */
    suspend fun changeExactLocalVisibility(
        id: String,
        incarnation: String,
        generationMs: Long,
        revision: String,
        restore: Boolean
    ): OwnPublication {
        check(!closed)
        repository.changeExactLocalVisibility(id, incarnation, generationMs, revision, restore)
        val confirmed = checkNotNull(readForLocalLink(id))
        val expected = if (restore) PublicationStatus.PUBLISHED else PublicationStatus.HIDDEN
        check(confirmed.incarnation == incarnation && confirmed.status == expected)
        publicationsChanged()
        return confirmed
    }

    /** Do not lose a confirmed publication update while another own-list operation is running. */
    fun publicationsChanged() {
        if (closed) return
        expertCatalog?.publicationsChanged()
        if (mutable.value.busy) refreshPending = true else refreshRegular()
    }
    fun hide(id: String) {
        if (mutable.value.items.none {
                it.id == id && it.status != PublicationStatus.HIDDEN
            }
        ) {
            return
        }
        launchAction {
            repository.hideOwnDesign(id)
            repository.loadOwnPublications()
        }
    }
    fun restore(id: String) {
        if (mutable.value.items.none {
                it.id == id && it.status == PublicationStatus.HIDDEN &&
                    it.canRestore
            }
        ) {
            return
        }
        launchAction {
            repository.restoreOwnDesign(id)
            repository.loadOwnPublications()
        }
    }

    fun publish(id: String, revision: String) {
        if (mutable.value.items.none {
                it.id == id && it.status == PublicationStatus.DRAFT &&
                    it.draftPublishRevision == revision
            }
        ) {
            return
        }
        launchAction(publishingId = id) {
            repository.publishOwnDraft(id, revision)
            repository.loadOwnPublications()
        }
    }

    fun canRecoverGallery(item: OwnPublication): Boolean = recoverRegularGallery != null &&
        item.status == PublicationStatus.PUBLISHED && item.thumbnail != null && item.sourceRevision != null &&
        item.incarnation?.matches(Regex("[1-9][0-9]{0,10}:(0|[1-9][0-9]{0,8})")) == true

    /** One explicit owner-detail action, never a new share or a catalog-wide recovery. */
    fun recoverGallery(id: String, incarnation: String) {
        val recover = recoverRegularGallery ?: return
        if (closed || mutable.value.busy) return
        val selected = mutable.value.items.singleOrNull { it.id == id && it.incarnation == incarnation }
            ?.takeIf(::canRecoverGallery) ?: return
        val generation = ++revision
        mutable.value = mutable.value.copy(busy = true, galleryDelivery = null)
        job = viewModelScope.launch {
            var status = OwnGalleryDelivery.Unknown
            try {
                // Reuse the bounded owner-only authoritative read; only the chosen exact item proceeds.
                val current = readForLocalLink(id)?.takeIf {
                    canRecoverGallery(it) && it.incarnation == incarnation && it.sourceRevision == selected.sourceRevision
                }
                if (current != null && !closed && generation == revision) status = recover(current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The current item may be stale or the server unavailable. Never try another target.
            } finally {
                if (!closed && generation == revision) {
                    mutable.value = mutable.value.copy(busy = false,
                        galleryDelivery = OwnGalleryDeliveryFeedback(id, incarnation, status))
                    if (refreshPending) { refreshPending = false; refreshRegular() }
                }
            }
        }
    }

    private fun launchAction(
        publishingId: String? = null,
        action: suspend () -> List<OwnPublication>
    ) {
        if (closed || mutable.value.busy) return
        val generation = ++revision
        mutable.value = mutable.value.copy(busy = true, failure = null, publishingId = publishingId)
        job = viewModelScope.launch {
            try {
                val items = action()
                require(items.size <= 10 && items.map { it.slot }.distinct().size == items.size)
                if (generation ==
                    revision
                ) {
                    mutable.value =
                        OwnPublicationsState(items.sortedBy { it.slot }, loaded = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation ==
                    revision
                ) {
                    mutable.value = OwnPublicationsState(failure = communityFailure(e))
                }
            } finally {
                if (!closed && generation == revision && refreshPending) {
                    refreshPending = false
                    refreshRegular()
                }
            }
        }
    }
    fun close() {
        closed = true
        revision++
        refreshPending = false
        expertCatalog?.close()
        job?.cancel()
        mutable.value = OwnPublicationsState()
    }
}
