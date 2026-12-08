package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class CommunityScreen { GALLERY, DETAILS, PUBLISH }

data class CommunityUiState(
    val screen: CommunityScreen = CommunityScreen.GALLERY,
    val gallery: GalleryState = GalleryState(),
    val order: CatalogOrder = CatalogOrder.NEWEST,
    val canLoadMore: Boolean = false,
    val loadingMore: Boolean = false,
    val actionFailed: Boolean = false,
    val social: DesignSocialState? = null,
    val publication: PublicationDraft = PublicationDraft(),
)

fun mergeCatalog(current: List<GalleryDesign>, page: List<GalleryDesign>): List<GalleryDesign> =
    (current + page).associateBy { it.id }.values.toList()

/** One ViewModel per authenticated session. Dispose/reset on logout or account change. */
class CommunityViewModel(
    private val catalog: CommunityCatalogRepository,
    private val socialRepository: CommunitySocialRepository,
) : ViewModel() {
    private val mutable = MutableStateFlow(CommunityUiState())
    val state = mutable.asStateFlow()
    private var cursor: CatalogCursor? = null
    // At most one first page per category/order, scoped to this authenticated host.
    private val recentPages = mutableMapOf<CatalogQuery, List<GalleryDesign>>()
    private var galleryJob: Job? = null
    private var socialJob: Job? = null
    private var revision = 0L
    private var socialRevision = 0L
    private var closed = false

    fun ensureLoaded() {
        if (recentPages.isEmpty() && galleryJob?.isActive != true) refresh()
    }

    fun refresh() {
        if (closed) return
        galleryJob?.cancel()
        socialJob?.cancel()
        socialJob = null
        socialRevision++
        val generation = ++revision
        cursor = null
        val old = mutable.value
        val query = CatalogQuery(old.gallery.filter.category, old.order)
        val hadReady = old.gallery.loadState == GalleryLoadState.Ready && recentPages.isNotEmpty()
        mutable.value = old.copy(screen = CommunityScreen.GALLERY, gallery = old.gallery.copy(
            designs = if (hadReady) recentPages[query] ?: old.gallery.designs else emptyList(),
            selectedDesignId = null,
            loadState = if (hadReady) GalleryLoadState.Ready else GalleryLoadState.Loading,
            refreshing = hadReady, failure = null),
            canLoadMore = false, loadingMore = false, social = null, actionFailed = false, publication = PublicationDraft())
        galleryJob = viewModelScope.launch {
            try {
                val ignored = catalog.loadIgnoredCreators()
                val page = catalog.loadPage(query)
                if (generation == revision) {
                    cursor = page.next
                    recentPages[query] = page.designs
                    val now = mutable.value
                    mutable.value = now.copy(gallery = now.gallery.copy(
                        filter = now.gallery.filter.copy(ignoredCreators = ignored),
                        designs = mergeCatalog(emptyList(), page.designs), loadState = GalleryLoadState.Ready,
                        refreshing = false),
                        canLoadMore = cursor != null)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == revision) mutable.value = mutable.value.let {
                    recentPages.clear()
                    it.copy(gallery = it.gallery.copy(designs = emptyList(), refreshing = false,
                        loadState = GalleryLoadState.Failed, failure = communityFailure(e)))
                }
            }
        }
    }

    fun loadMore() {
        if (closed) return
        val next = cursor ?: return
        val old = mutable.value
        if (old.loadingMore || old.gallery.loadState != GalleryLoadState.Ready) return
        val generation = revision
        mutable.value = old.copy(loadingMore = true, actionFailed = false)
        galleryJob = viewModelScope.launch {
            try {
                val page = catalog.loadPage(CatalogQuery(old.gallery.filter.category, old.order), next)
                if (generation == revision) {
                    cursor = page.next
                    val now = mutable.value
                    mutable.value = now.copy(gallery = now.gallery.copy(designs = mergeCatalog(now.gallery.designs, page.designs)),
                        loadingMore = false, canLoadMore = cursor != null)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (generation == revision) mutable.value = mutable.value.copy(loadingMore = false, actionFailed = true)
            }
        }
    }

    fun search(value: String) {
        if (closed) return
        val old = mutable.value
        mutable.value = old.copy(gallery = old.gallery.copy(filter = old.gallery.filter.copy(search = value.take(100))))
    }

    fun category(value: CommunityCategory?) {
        if (closed) return
        val old = mutable.value
        if (old.gallery.filter.category == value) return
        mutable.value = old.copy(gallery = old.gallery.copy(filter = old.gallery.filter.copy(category = value)))
        refresh()
    }

    fun order(value: CatalogOrder) {
        if (closed || mutable.value.order == value) return
        mutable.value = mutable.value.copy(order = value)
        refresh()
    }

    fun select(id: String) {
        if (closed) return
        val old = mutable.value
        val gallery = old.gallery.copy(selectedDesignId = id)
        if (selectedDesign(gallery) == null || gallery.loadState != GalleryLoadState.Ready || gallery.refreshing) return
        socialJob?.cancel()
        socialJob = null
        socialRevision++
        mutable.value = old.copy(screen = CommunityScreen.DETAILS, gallery = gallery, social = null, actionFailed = false)
        socialAction { socialRepository.loadSocial(id) }
    }

    fun retrySocial() = socialAction { socialRepository.loadSocial(it) }
    fun star(value: Boolean) = socialAction { socialRepository.setStar(it, value) }
    fun comment(text: String) = socialAction { socialRepository.saveComment(it, text) }
    fun deleteComment() = socialAction { socialRepository.deleteOwnComment(it) }

    private fun socialAction(action: suspend (String) -> DesignSocialState) {
        if (closed) return
        val old = mutable.value
        val id = selectedDesign(old.gallery)?.id ?: return
        if (old.screen != CommunityScreen.DETAILS || socialJob?.isActive == true) return
        val generation = ++socialRevision
        mutable.value = old.copy(social = old.social?.copy(submitting = true), actionFailed = false)
        socialJob = viewModelScope.launch {
            try {
                val result = action(id)
                require(result.designId == id) { "Mismatched social response" }
                if (generation == socialRevision) {
                    val now = mutable.value
                    mutable.value = now.copy(social = result.copy(submitting = false), gallery = now.gallery.copy(
                        designs = now.gallery.designs.map { if (it.id == id) it.copy(rating = result.rating) else it }))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (generation == socialRevision) mutable.value = mutable.value.let {
                    it.copy(social = it.social?.copy(submitting = false), actionFailed = true)
                }
            }
        }
    }

    fun openPublish() {
        if (closed) return
        back()
        mutable.value = mutable.value.copy(screen = CommunityScreen.PUBLISH, publication = PublicationDraft())
    }

    fun publication(value: PublicationDraft) {
        if (closed) return
        val old = mutable.value
        if (old.screen == CommunityScreen.PUBLISH) {
            val changed = value.copy(confirmedPublic = false) != old.publication.copy(confirmedPublic = false)
            mutable.value = old.copy(publication = if (changed) value.copy(confirmedPublic = false) else value)
        }
    }

    fun back() {
        if (closed) return
        socialJob?.cancel()
        socialJob = null
        socialRevision++
        val old = mutable.value
        mutable.value = old.copy(screen = CommunityScreen.GALLERY, social = null, actionFailed = false,
            gallery = old.gallery.copy(selectedDesignId = null), publication = PublicationDraft())
    }

    /** Terminal disposal: a new identity requires a new controller. */
    fun close() {
        if (closed) return
        closed = true
        resetSession()
    }

    fun resetSession() {
        galleryJob?.cancel()
        socialJob?.cancel()
        galleryJob = null
        socialJob = null
        revision++
        socialRevision++
        cursor = null
        recentPages.clear()
        mutable.value = CommunityUiState()
    }
}
