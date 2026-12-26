package com.alroy.pointify.community

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
    val homeCatalog: List<GalleryDesign>? = null,
    val homeLoading: Boolean = false,
    val homeFailure: CommunityFailure? = null,
    val homeStars: Map<String, Boolean> = emptyMap(),
    val homeStarBusy: Set<String> = emptySet(),
    val homeStarChecking: Set<String> = emptySet(),
    val homeStarFailures: Set<String> = emptySet(),
    val homeStarCommits: Map<String, Int> = emptyMap(),
    val publicCatalog: Boolean = false,
    val collection: CatalogCollection = CatalogCollection.DESIGNS,
    val myShapesCreatorId: String? = null,
)

fun mergeCatalog(current: List<GalleryDesign>, page: List<GalleryDesign>): List<GalleryDesign> =
    (current + page).associateBy { it.id }.values.toList()

/** One ViewModel per authenticated session. Dispose/reset on logout or account change. */

class CommunityViewModel(
    private val catalog: CommunityCatalogRepository,
    private val socialRepository: CommunitySocialRepository,
    val canInteract: Boolean = true,
    val canBrowseExpert: Boolean = false,
) : ViewModel() {
    private val mutable = MutableStateFlow(CommunityUiState())
    val state = mutable.asStateFlow()
    private var cursor: CatalogCursor? = null
    private var loadedPages = 0
    // At most one first page per collection/category/order, scoped to this authenticated host.
    private val recentPages = mutableMapOf<CatalogQuery, List<GalleryDesign>>()
    private var galleryJob: Job? = null
    private val homeStarJobs = mutableMapOf<String, Job>()
    private val homeStarRetryTargets = mutableMapOf<String, Boolean>()
    private val cardStarVersions = mutableMapOf<String, Long>()
    private data class CachedDetail(
        val snapshot: GalleryDesign,
        val result: DesignSocialState,
        val readAt: Long,
    )
    private val detailCache = mutableMapOf<String, CachedDetail>()
    private suspend fun <T : Any> boundedSocial(block: suspend () -> T): T =
        withTimeoutOrNull(10_000L) { block() } ?: error("Community request timed out")

    private fun cacheDetail(result: DesignSocialState) {
        val design = selectedDesign(mutable.value.gallery) ?: return
        if (design.id == result.designId) {
            detailCache.remove(result.designId)
            detailCache[result.designId] = CachedDetail(design, result, System.nanoTime())
            if (detailCache.size > 64) detailCache.remove(detailCache.keys.first())
        }
    }

    private fun cachedDetail(design: GalleryDesign): CachedDetail? =
        detailCache[design.id]?.takeIf { it.snapshot == design }
    private var homeJob: Job? = null
    private var homeRevision = 0L
    private var homeReadRevision = 0L
    private var homeLoadedAt: Long? = null
    private var galleryInitialized = false
    private var loadedQuery: CatalogQuery? = null
    private var socialJob: Job? = null
    private var socialReadIsQuiet = false
    private var revision = 0L
    private var socialRevision = 0L
    private var closed = false
    private var homeVisible = false
    private var galleryVisible = false
    private var quietReading = false

    fun setHomeVisible(value: Boolean) { homeVisible = value }
    fun setGalleryVisible(value: Boolean) { galleryVisible = value }

    /** One bounded foreground reconciliation. No loading state is emitted for an existing snapshot. */
    suspend fun reconcileVisible() {
        if (closed || quietReading || galleryJob?.isActive == true || homeJob?.isActive == true) return
        val before = mutable.value
        if (before.homeStarBusy.isNotEmpty()) return
        val query = before.catalogQuery()
        val gallery = galleryVisible && loadedQuery == query && galleryInitialized &&
            before.screen == CommunityScreen.GALLERY && before.gallery.loadState == GalleryLoadState.Ready
        val home = !gallery && homeVisible && before.homeCatalog != null && before.homeFailure == null
        if (!gallery && !home) return
        val wanted = if (gallery) query else CatalogQuery()
        val pages = if (gallery) loadedPages.coerceAtLeast(1) else 1
        val generation = revision
        val homeGeneration = homeReadRevision
        val stars = cardStarVersions.toMap()
        quietReading = true
        try {
            val ignored = catalog.loadIgnoredCreators()
            val result = catalog.loadDiscoverPages(wanted, pages)
            val public = catalog.isPublicCatalog()
            val now = mutable.value
            if (closed || generation != revision || homeGeneration != homeReadRevision ||
                stars != cardStarVersions || now.homeStarBusy.isNotEmpty() ||
                (gallery && (!galleryVisible || now.catalogQuery() != wanted ||
                    now.screen != CommunityScreen.GALLERY)) || (home && !homeVisible)
            ) return
            val previous = (now.homeCatalog.orEmpty() + now.gallery.designs).associateBy { it.id }
            val changed = result.designs.filter { previous[it.id]?.rating != it.rating }
                .map { it.id }.toSet()
            changed.forEach { id ->
                homeStarJobs[id]?.cancel()
                detailCache.remove(id)
                cardStarVersions[id] = (cardStarVersions[id] ?: 0L) + 1
            }
            val newGallery = now.gallery.copy(
                filter = now.gallery.filter.copy(ignoredCreators = ignored),
                designs = if (gallery) result.designs else now.gallery.designs,
            )
            recentPages[wanted] = result.firstPage
            if (gallery) {
                cursor = result.next
                loadedPages = result.pages
            }
            val default = wanted == CatalogQuery()
            if (default) homeLoadedAt = System.nanoTime()
            // StateFlow performs equality conflation: unchanged data does not re-render.
            mutable.value = now.copy(
                gallery = newGallery,
                canLoadMore = if (gallery) cursor != null else now.canLoadMore,
                homeCatalog = if (default) result.firstPage else now.homeCatalog,
                publicCatalog = if (default) public else now.publicCatalog,
                homeStars = now.homeStars - changed,
                homeStarChecking = now.homeStarChecking - changed,
            )
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            // Never retain an owner-bound snapshot following an actual access failure.
            if (!closed && generation == revision && homeGeneration == homeReadRevision &&
                ((gallery && galleryVisible) || (home && homeVisible))
            ) {
                val failure = communityFailure(e)
                if (failure == CommunityFailure.ACCESS) {
                    resetSession()
                } else if (failure != CommunityFailure.CONNECTION || !before.publicCatalog || wanted.creatorId != null) {
                    val now = mutable.value
                    recentPages.remove(wanted)
                    if (gallery) {
                        cursor = null
                        loadedPages = 0
                        loadedQuery = null
                    }
                    val default = wanted == CatalogQuery()
                    if (default) homeLoadedAt = null
                    mutable.value = now.copy(
                        gallery = if (gallery) now.gallery.copy(designs = emptyList(),
                            loadState = GalleryLoadState.Failed, failure = failure) else now.gallery,
                        canLoadMore = if (gallery) false else now.canLoadMore,
                        homeCatalog = if (default) null else now.homeCatalog,
                        homeFailure = if (default) failure else now.homeFailure,
                        publicCatalog = if (default) false else now.publicCatalog,
                    )
                }
            }
        } finally {
            quietReading = false
        }
    }

    internal suspend fun detailCreator(design: GalleryDesign): CreatorProfile? {
        val current = mutable.value
        if (closed || !canInteract || current.collection != CatalogCollection.DESIGNS ||
            current.screen != CommunityScreen.DETAILS || selectedDesign(current.gallery)?.id != design.id) return null
        val profile = try {
            socialRepository.loadCreator(design.creatorId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return profile?.takeIf { !closed && it.id == design.creatorId && validCreatorProfile(it) &&
            selectedDesign(mutable.value.gallery)?.id == design.id }
    }

    private fun CommunityUiState.catalogQuery() =
        CatalogQuery(gallery.filter.category, order, collection, myShapesCreatorId)

    val canBrowseOwnDesigns: Boolean get() = canInteract && catalog.supportsOwnerExpertCatalog

    fun openMyPublishedShapes(authenticatedOwner: String): Boolean {
        if (closed || !canBrowseOwnDesigns || authenticatedOwner.isBlank()) return false
        val old = mutable.value
        mutable.value = old.copy(
            collection = CatalogCollection.DESIGNS,
            order = CatalogOrder.NEWEST,
            myShapesCreatorId = authenticatedOwner,
            gallery = old.gallery.copy(filter = old.gallery.filter.copy(category = null, search = "")),
        )
        refresh()
        return true
    }

    fun clearMyPublishedShapes() {
        if (closed || mutable.value.myShapesCreatorId == null) return
        val old = mutable.value
        mutable.value = old.copy(
            myShapesCreatorId = null,
            gallery = old.gallery.copy(filter = old.gallery.filter.copy(search = "")),
        )
        refresh()
    }

    fun ensureLoaded(refreshOnEntry: Boolean = false) {
        val reopenGallery = refreshOnEntry && mutable.value.screen == CommunityScreen.GALLERY
        if ((!galleryInitialized || reopenGallery) && galleryJob?.isActive != true) {
            refreshCatalog(preserveLoadedPages = reopenGallery && galleryInitialized)
        }
    }

    fun refresh() = refreshCatalog(preserveLoadedPages = loadedQuery == mutable.value.catalogQuery())

    private fun refreshCatalog(preserveLoadedPages: Boolean) {
        if (closed) return
        homeJob?.cancel()
        homeReadRevision++
        // Catalog refresh must not cancel an independent, exact-card star operation.
        galleryJob?.cancel()
        socialJob?.cancel()
        socialJob = null
        socialRevision++
        val generation = ++revision
        val old = mutable.value
        val query = old.catalogQuery()
        val retainWindow = preserveLoadedPages && loadedQuery == query && galleryInitialized
        val pagesRequested = if (retainWindow) loadedPages.coerceAtLeast(1) else 1
        val commitsAtStart = old.homeStarCommits
        cursor = null
        if (!retainWindow) loadedPages = 0
        val defaultQuery = query == CatalogQuery()
        val hadReady = retainWindow || recentPages.containsKey(query)
        val visibleDuringRead = when {
            !hadReady -> emptyList()
            retainWindow -> old.gallery.designs
            else -> recentPages[query].orEmpty()
        }
        mutable.value = old.copy(screen = CommunityScreen.GALLERY, gallery = old.gallery.copy(
            designs = visibleDuringRead,
            selectedDesignId = null,
            loadState = if (hadReady) GalleryLoadState.Ready else GalleryLoadState.Loading,
            refreshing = hadReady, failure = null),
            canLoadMore = false, loadingMore = false, social = null, actionFailed = false,
            publication = PublicationDraft(), homeLoading = false)
        galleryJob = viewModelScope.launch {
            try {
                val ignored = catalog.loadIgnoredCreators()
                val page = catalog.loadDiscoverPages(query, pagesRequested)
                val publicCatalog = catalog.isPublicCatalog()
                if (generation == revision) {
                    cursor = page.next
                    loadedPages = page.pages
                    galleryInitialized = true
                    loadedQuery = query
                    val now = mutable.value
                    val ratings = (now.gallery.designs + now.homeCatalog.orEmpty())
                        .associateBy { it.id }
                    fun committedRatings(items: List<GalleryDesign>) = items.map { item ->
                        val changed = now.homeStarCommits[item.id] != commitsAtStart[item.id]
                        if (changed) ratings[item.id]?.let { item.copy(rating = it.rating) } ?: item else item
                    }
                    val changedStars = page.designs.filter { item ->
                        val previous = ratings[item.id]
                        previous != null && previous.rating != item.rating &&
                            item.id !in now.homeStarBusy &&
                            now.homeStarCommits[item.id] == commitsAtStart[item.id]
                    }.map { it.id }.toSet()
                    // Only changed ratings need exact viewer-state hydration; stable cards keep their state.
                    changedStars.forEach { id ->
                        homeStarJobs[id]?.cancel()
                        detailCache.remove(id)
                        cardStarVersions[id] = (cardStarVersions[id] ?: 0L) + 1
                    }
                    val firstPage = committedRatings(page.firstPage)
                    recentPages[query] = firstPage
                    if (defaultQuery) homeLoadedAt = System.nanoTime()
                    mutable.value = now.copy(gallery = now.gallery.copy(
                        filter = now.gallery.filter.copy(ignoredCreators = ignored),
                        designs = mergeCatalog(emptyList(), committedRatings(page.designs)), loadState = GalleryLoadState.Ready,
                        refreshing = false),
                        canLoadMore = cursor != null,
                        homeStars = now.homeStars - changedStars,
                        homeStarChecking = now.homeStarChecking - changedStars,
                        homeCatalog = if (defaultQuery) firstPage else now.homeCatalog,
                        homeFailure = if (defaultQuery) null else now.homeFailure,
                        publicCatalog = if (defaultQuery) publicCatalog else now.publicCatalog)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == revision) mutable.value = mutable.value.let {
                    loadedPages = 0
                    loadedQuery = null
                    val failure = communityFailure(e)
                    val failedGallery = it.gallery.copy(designs = emptyList(), refreshing = false,
                        loadState = GalleryLoadState.Failed, failure = failure)
                    if (!defaultQuery) {
                        if (query.collection == CatalogCollection.EXPERT) {
                            recentPages.keys.removeAll { key -> key.collection == CatalogCollection.EXPERT }
                        } else {
                            recentPages.remove(query)
                        }
                        it.copy(gallery = failedGallery)
                    } else {
                        val keepPublic = it.publicCatalog && failure == CommunityFailure.CONNECTION
                        recentPages.clear()
                        homeLoadedAt = null
                        it.copy(homeCatalog = it.homeCatalog.takeIf { keepPublic }, homeFailure = failure,
                            publicCatalog = keepPublic, gallery = failedGallery)
                    }
                }
            }
        }
    }

    /** A bounded, shared first page; never start duplicate reads while the gallery is loading. */
    fun ensureHomeLoaded() = loadHome(retry = false)

    fun retryHome() = loadHome(retry = true)

    private fun loadHome(retry: Boolean) {
        val old = mutable.value
        if (closed || homeJob?.isActive == true || galleryJob?.isActive == true ||
            old.gallery.refreshing || old.homeStarBusy.isNotEmpty()) return
        if (retry != (old.homeFailure != null)) return
        val isDefaultGallery = old.catalogQuery() == CatalogQuery()
        if (!retry && !galleryInitialized && old.gallery.loadState == GalleryLoadState.Loading &&
            old.screen == CommunityScreen.GALLERY && isDefaultGallery
        ) {
            ensureLoaded()
            return
        }
        if (!retry && homeLoadedAt != null) return
        val generation = ++homeReadRevision
        mutable.value = old.copy(homeLoading = true)
        homeJob = viewModelScope.launch {
            try {
                val ignored = catalog.loadIgnoredCreators()
                val page = catalog.loadPage(CatalogQuery())
                val publicCatalog = catalog.isPublicCatalog()
                if (generation == homeReadRevision) {
                    homeLoadedAt = System.nanoTime()
                    recentPages[CatalogQuery()] = page.designs
                    val current = mutable.value
                    mutable.value = current.copy(homeCatalog = page.designs, homeLoading = false,
                        publicCatalog = publicCatalog, homeFailure = null,
                        gallery = current.gallery.copy(filter = current.gallery.filter.copy(
                            ignoredCreators = ignored)))
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == homeReadRevision) {
                    val failure = communityFailure(e)
                    val current = mutable.value
                    val cached = current.homeCatalog.takeIf {
                        current.publicCatalog && failure == CommunityFailure.CONNECTION
                    }
                    homeLoadedAt = null
                    if (cached == null) recentPages.remove(CatalogQuery())
                    mutable.value = current.copy(homeCatalog = cached, publicCatalog = cached != null,
                        homeFailure = failure, homeLoading = false)
                }
            }
        }
    }

    fun loadMore() {
        if (closed) return
        val next = cursor ?: return
        val old = mutable.value
        if (old.loadingMore || old.gallery.loadState != GalleryLoadState.Ready) return
        // Invalidate an in-flight quiet read before changing the loaded window.
        val generation = ++revision
        mutable.value = old.copy(loadingMore = true, actionFailed = false)
        galleryJob = viewModelScope.launch {
            try {
                val page = catalog.loadOwnDiscover(old.catalogQuery(), next)
                if (generation == revision) {
                    cursor = page.next
                    loadedPages++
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

    fun collection(value: CatalogCollection) {
        val old = mutable.value
        if (closed || old.myShapesCreatorId != null || old.collection == value ||
            (value == CatalogCollection.EXPERT && !canBrowseExpert)
        ) return
        mutable.value = old.copy(collection = value, order = CatalogOrder.NEWEST,
            gallery = old.gallery.copy(filter = old.gallery.filter.copy(category = null, search = "")))
        refresh()
    }

    fun search(value: String) {
        if (closed) return
        val old = mutable.value
        mutable.value = old.copy(gallery = old.gallery.copy(filter = old.gallery.filter.copy(search = value.take(100))))
    }

    fun category(value: CommunityCategory?) {
        if (closed) return
        val old = mutable.value
        if (old.myShapesCreatorId != null || old.gallery.filter.category == value) return
        mutable.value = old.copy(gallery = old.gallery.copy(filter = old.gallery.filter.copy(category = value)))
        refresh()
    }

    fun order(value: CatalogOrder) {
        if (closed || mutable.value.myShapesCreatorId != null || mutable.value.order == value ||
            mutable.value.collection == CatalogCollection.EXPERT
        ) return
        mutable.value = mutable.value.copy(order = value)
        refresh()
    }

    /** Share authoritative star state between both feeds and the selected detail. */
    private fun CommunityUiState.withCardStar(id: String, starred: Boolean, rating: Int): CommunityUiState = copy(
        homeStars = homeStars + (id to starred),
        homeStarFailures = homeStarFailures - id,
        homeCatalog = homeCatalog?.map { if (it.id == id) it.copy(rating = rating) else it },
        gallery = gallery.copy(designs = gallery.designs.map { if (it.id == id) it.copy(rating = rating) else it }),
        social = social?.let { if (it.designId == id) it.copy(starred = starred, rating = rating) else it },
    )

    private fun hasCard(id: String, inGallery: Boolean): Boolean {
        val current = mutable.value
        if (inGallery) {
            return current.collection == CatalogCollection.DESIGNS &&
                current.gallery.loadState == GalleryLoadState.Ready &&
                current.gallery.designs.any { it.id == id }
        }
        return current.homeFailure == null &&
            (current.homeCatalog.orEmpty() + current.gallery.designs).any { it.id == id }
    }

    /** Hydrate only visible cards; deduplicate requests within this authenticated session. */
    fun ensureCardStar(id: String, inGallery: Boolean = false) {
        val old = mutable.value
        if (closed || !canInteract || old.gallery.refreshing || id in old.homeStars ||
            (old.screen == CommunityScreen.DETAILS && old.gallery.selectedDesignId == id) ||
            id in old.homeStarBusy || id in old.homeStarFailures ||
            homeStarJobs[id]?.isActive == true || !hasCard(id, inGallery)) return
        val generation = homeRevision
        val version = cardStarVersions[id] ?: 0L
        mutable.value = old.copy(homeStarChecking = old.homeStarChecking + id)
        homeStarJobs[id] = viewModelScope.launch {
            try {
                val result = boundedSocial { socialRepository.loadStar(id) }
                if (!closed && generation == homeRevision && result.designId == id &&
                    version == (cardStarVersions[id] ?: 0L) && id !in mutable.value.homeStars) {
                    mutable.value = mutable.value.withCardStar(id, result.starred, result.rating)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (!closed && generation == homeRevision && version == (cardStarVersions[id] ?: 0L)) {
                    val current = mutable.value
                    mutable.value = current.copy(homeStarFailures = current.homeStarFailures + id)
                }
            }
            finally {
                if (!closed && generation == homeRevision && version == (cardStarVersions[id] ?: 0L)) {
                    val current = mutable.value
                    mutable.value = current.copy(homeStarChecking = current.homeStarChecking - id)
                }
            }
        }
    }

    fun toggleHomeStar(id: String) = toggleCardStar(id, inGallery = false)

    fun toggleGalleryStar(id: String) = toggleCardStar(id, inGallery = true)

    private fun toggleCardStar(id: String, inGallery: Boolean) {
        val old = mutable.value
        if (closed || !canInteract || old.gallery.refreshing ||
            !hasCard(id, inGallery) || id in old.homeStarBusy ||
            (old.screen == CommunityScreen.DETAILS && old.gallery.selectedDesignId == id)) return
        homeStarJobs[id]?.cancel()
        detailCache.remove(id)
        val generation = homeRevision
        cardStarVersions[id] = (cardStarVersions[id] ?: 0L) + 1
        mutable.value = old.copy(homeStarBusy = old.homeStarBusy + id,
            homeStarChecking = old.homeStarChecking - id,
            homeStarFailures = old.homeStarFailures - id, actionFailed = false)
        homeStarJobs[id] = viewModelScope.launch {
            var desired = homeStarRetryTargets[id]
            try {
                val initial = boundedSocial { socialRepository.loadStar(id) }
                if (closed || generation != homeRevision || initial.designId != id || !initial.canStar) return@launch
                val requested = desired ?: !initial.starred
                desired = requested
                val result = boundedSocial { socialRepository.setStar(id, requested) }
                require(result.designId == id) { "Mismatched star response" }
                if (!closed && generation == homeRevision) {
                    homeStarRetryTargets.remove(id)
                    val now = mutable.value
                    mutable.value = now.withCardStar(id, result.starred, result.rating).copy(
                        homeStarCommits = now.homeStarCommits + (id to ((now.homeStarCommits[id] ?: 0) + 1)),
                    )
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (!closed && generation == homeRevision) {
                    // A lost acknowledgement may leave the desired value already committed.
                    desired?.let { homeStarRetryTargets[id] = it }
                    val now = mutable.value
                    mutable.value = now.copy(homeStarFailures = now.homeStarFailures + id)
                }
            } finally {
                if (!closed && generation == homeRevision) {
                    mutable.value = mutable.value.let { it.copy(homeStarBusy = it.homeStarBusy - id) }
                }
            }
        }
    }

    fun selectFromHome(id: String) {
        if (closed || mutable.value.gallery.refreshing) return
        val old = mutable.value
        val home = old.homeCatalog ?: return
        if (home.none { it.id == id }) return
        if (old.myShapesCreatorId != null || old.collection != CatalogCollection.DESIGNS ||
            old.gallery.loadState != GalleryLoadState.Ready ||
            old.gallery.designs.none { it.id == id }
        ) {
            galleryJob?.cancel()
            revision++
            cursor = null
            loadedPages = 1
            mutable.value = old.copy(collection = CatalogCollection.DESIGNS, order = CatalogOrder.NEWEST, canLoadMore = false,
                loadingMore = false, myShapesCreatorId = null, gallery = old.gallery.copy(designs = home,
                    loadState = GalleryLoadState.Ready, failure = null,
                    filter = old.gallery.filter.copy(category = null, search = "")))
        }
        select(id)
    }

    fun select(id: String) {
        if (closed) return
        val old = mutable.value
        val gallery = old.gallery.copy(selectedDesignId = id)
        val selected = selectedDesign(gallery) ?: return
        if (gallery.loadState != GalleryLoadState.Ready || gallery.refreshing || id in old.homeStarBusy) return
        socialJob?.cancel()
        socialJob = null
        socialRevision++
        val cached = cachedDetail(selected)
        mutable.value = old.copy(screen = CommunityScreen.DETAILS, gallery = gallery, social = cached?.result, actionFailed = false)
        if (old.collection == CatalogCollection.DESIGNS && selected.expertMime == null) {
            val stale = cached == null || System.nanoTime() - cached.readAt >= 30_000_000_000L
            if (stale) socialAction(quietRefresh = cached != null) { socialRepository.loadSocial(id) }
        }
    }

    fun retrySocial() = socialAction { socialRepository.loadSocial(it) }
    fun star(value: Boolean) {
        if (canInteract) socialAction(refreshAfterCommit = true) { socialRepository.setStar(it, value) }
    }
    fun react(emoji: String?) {
        if (canInteract && (emoji == null || validCommunityReaction(emoji))) {
            socialAction { socialRepository.setReaction(it, emoji) }
        }
    }
    @Suppress("UNUSED_PARAMETER")
    fun comment(text: String) = Unit
    fun deleteComment() = socialAction { socialRepository.deleteOwnComment(it) }

    private fun socialAction(
        refreshAfterCommit: Boolean = false,
        quietRefresh: Boolean = false,
        action: suspend (String) -> DesignSocialState,
    ) {
        if (closed) return
        val old = mutable.value
        val selected = selectedDesign(old.gallery) ?: return
        val id = selected.id
        if (old.screen != CommunityScreen.DETAILS || old.collection != CatalogCollection.DESIGNS ||
            selected.expertMime != null) return
        if (socialJob?.isActive == true) {
            if (!socialReadIsQuiet || quietRefresh) return
            socialJob?.cancel()
        }
        val generation = ++socialRevision
        socialReadIsQuiet = quietRefresh
        homeStarJobs.remove(id)?.cancel()
        cardStarVersions[id] = (cardStarVersions[id] ?: 0L) + 1
        detailCache.remove(id)
        mutable.value = old.copy(
            social = old.social?.copy(submitting = !quietRefresh), actionFailed = false,
            homeStarChecking = old.homeStarChecking - id,
            homeStars = if (refreshAfterCommit) old.homeStars - id else old.homeStars,
        )
        socialJob = viewModelScope.launch {
            try {
                val result = boundedSocial { action(id) }
                require(result.designId == id) { "Mismatched social response" }
                if (!closed && generation == socialRevision) {
                    homeStarRetryTargets.remove(id)
                    val now = mutable.value
                    val committed = now.withCardStar(id, result.starred, result.rating)
                    val detail = if (refreshAfterCommit) committed.social ?: result else result
                    mutable.value = committed.copy(social = detail.copy(submitting = false))
                    cacheDetail(detail.copy(submitting = false))
                    if (refreshAfterCommit) refreshStarDetails(id, generation)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (generation == socialRevision) mutable.value = mutable.value.let {
                    it.copy(social = it.social?.copy(submitting = false), actionFailed = true)
                }
            } finally {
                if (!closed && generation == socialRevision) {
                    socialReadIsQuiet = false
                    val now = mutable.value
                    mutable.value = now.copy(social = now.social?.copy(submitting = false))
                }
            }
        }
    }

    private fun refreshStarDetails(id: String, generation: Long) {
        viewModelScope.launch {
            try {
                val detail = boundedSocial { socialRepository.loadSocial(id) }
                if (!closed && generation == socialRevision && detail.designId == id) {
                    val now = mutable.value
                    val confirmed = now.social ?: return@launch
                    if (confirmed.designId != id || confirmed.viewerId != detail.viewerId ||
                        confirmed.creatorId != detail.creatorId) return@launch
                    // The post-commit read is for reactions/comments only. A stale response must
                    // not replace the atomic star state from setStar or mark another request idle.
                    val merged = confirmed.copy(
                        comments = detail.comments,
                        reaction = detail.reaction,
                        reactionCounts = detail.reactionCounts,
                        reactionsAvailable = detail.reactionsAvailable,
                    )
                    mutable.value = now.copy(social = merged)
                    cacheDetail(merged)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* The successful star is independent of this presentation refresh. */ }
        }
    }

    fun openPublish() {
        if (closed || !canInteract) return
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
        homeJob?.cancel()
        homeStarJobs.values.forEach { it.cancel() }
        homeStarJobs.clear()
        homeStarRetryTargets.clear()
        cardStarVersions.clear()
        detailCache.clear()
        socialJob?.cancel()
        homeJob = null
        homeLoadedAt = null
        galleryInitialized = false
        loadedQuery = null
        homeRevision++
        homeReadRevision++
        galleryJob = null
        socialJob = null
        revision++
        socialRevision++
        cursor = null
        loadedPages = 0
        recentPages.clear()
        mutable.value = CommunityUiState()
    }
}
