package com.alroy.pointify.community

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class CommunityViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val design = GalleryDesign("a","creator","Creator","Arrow","",CommunityCategory.CLASSIC,1)
    private val social = object : CommunitySocialRepository {
        override suspend fun loadSocial(designId: String) = DesignSocialState(designId,"creator","viewer",1,false)
        override suspend fun setStar(designId: String, starred: Boolean) = loadSocial(designId).copy(starred=starred,rating=if(starred) 2 else 1)
        override suspend fun saveComment(designId: String, text: String) = loadSocial(designId)
        override suspend fun deleteOwnComment(designId: String) = loadSocial(designId)
        override suspend fun loadCreator(creatorId: String): CreatorProfile? = null
        override suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean) = Unit
    }
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    @Test fun expertCatalogHasSeparatePagesAndNeverFeedsHome() = runTest(dispatcher) {
        val expert = design.copy(id = "e", expertMime = "image/gif")
        val expertPage = CompletableDeferred<CatalogPage>()
        val queries = mutableListOf<CatalogQuery>()
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                queries += query
                return if (query.collection == CatalogCollection.EXPERT) expertPage.await()
                else CatalogPage(listOf(design), null)
            }
        }
        val vm = CommunityViewModel(repo, social, canInteract = false, canBrowseExpert = true)
        vm.refresh()
        runCurrent()
        vm.collection(CatalogCollection.EXPERT)
        runCurrent()
        assertTrue(vm.state.value.gallery.designs.isEmpty())
        expertPage.complete(CatalogPage(listOf(expert), null))
        runCurrent()
        assertEquals(listOf(expert), vm.state.value.gallery.designs)
        assertEquals(listOf(design), vm.state.value.homeCatalog)
        vm.selectFromHome(design.id)
        runCurrent()
        assertEquals(CatalogCollection.DESIGNS, vm.state.value.collection)
        assertEquals(design, selectedDesign(vm.state.value.gallery))
        assertEquals(listOf(CatalogCollection.DESIGNS, CatalogCollection.EXPERT), queries.map { it.collection })
    }

    @Test
    fun myPublishedShapesUsesExactOwnerForEveryPageAndClearsCleanly() = runTest(dispatcher) {
        val next = object : CatalogCursor {}
        val foreign = design.copy(id = "other", creatorId = "different-account")
        val legacyImage = design.copy(id = "legacy-image", hasImage = true)
        val expert = design.copy(id = "expert", expertMime = "image/png")
        val expertOwners = mutableListOf<String>()
        val scopes = mutableListOf<CatalogQuery>()
        val repo = object : CommunityCatalogRepository {
            override val supportsOwnerExpertCatalog = true

            override suspend fun loadOwnerExpertPage(owner: String, cursor: CatalogCursor?): CatalogPage {
                expertOwners += owner
                return CatalogPage(listOf(expert), null)
            }

            override suspend fun loadIgnoredCreators() = emptySet<String>()

            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                scopes += query
                return when {
                    query.creatorId == null -> CatalogPage(listOf(design, foreign), null)
                    cursor == null -> CatalogPage(listOf(design, legacyImage), next)
                    else -> CatalogPage(listOf(foreign), null)
                }
            }
        }
        val vm = CommunityViewModel(repo, social, canBrowseExpert = true)
        assertTrue(vm.openMyPublishedShapes(design.creatorId))
        runCurrent()
        assertEquals(listOf(design, expert), vm.state.value.gallery.designs)
        vm.category(CommunityCategory.CLASSIC)
        vm.order(CatalogOrder.POPULAR)
        vm.collection(CatalogCollection.EXPERT)
        vm.loadMore()
        runCurrent()
        val expected = CatalogQuery(creatorId = design.creatorId)
        assertEquals(listOf(expected, expected), scopes)
        assertEquals(listOf(design, expert), vm.state.value.gallery.designs)
        assertEquals(listOf(design.creatorId), expertOwners)
        assertTrue(vm.state.value.actionFailed)
        vm.clearMyPublishedShapes()
        runCurrent()
        assertNull(vm.state.value.myShapesCreatorId)
        assertEquals(CatalogQuery(), scopes.last())
        assertEquals(listOf(design, foreign), vm.state.value.gallery.designs)
        vm.close()
    }

    @Test
    fun guestCannotOpenMyPublishedShapes() = runTest(dispatcher) {
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), social, canInteract = false)
        assertFalse(vm.openMyPublishedShapes(design.creatorId))
        runCurrent()
        assertEquals(CommunityUiState(), vm.state.value)
        vm.close()
    }

    @Test
    fun verifiedOwnerCannotOpenPartialRegularOnlyDiscover() = runTest(dispatcher) {
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), social)
        assertFalse(vm.openMyPublishedShapes(design.creatorId))
        runCurrent()
        assertNull(vm.state.value.myShapesCreatorId)
        assertEquals(CommunityUiState(), vm.state.value)
        vm.close()
    }

    @Test
    fun galleryReentryRefreshesWithoutDuplicatesOrResettingDetail() = runTest(dispatcher) {
        val published = design.copy(id = "new")
        var reads = 0
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                reads++
                return CatalogPage(if (reads == 1) listOf(design) else listOf(published), null)
            }
        }
        val vm = CommunityViewModel(repo, social)
        vm.ensureLoaded()
        vm.ensureLoaded(refreshOnEntry = true)
        runCurrent()
        assertEquals(1, reads)
        assertEquals(listOf(design), vm.state.value.gallery.designs)
        vm.search("new")
        vm.ensureLoaded(refreshOnEntry = true)
        vm.ensureLoaded()
        runCurrent()
        assertEquals(2, reads)
        assertEquals(listOf(published), vm.state.value.gallery.designs)
        assertEquals("new", vm.state.value.gallery.filter.search)
        vm.select(published.id)
        runCurrent()
        vm.ensureLoaded(refreshOnEntry = true)
        runCurrent()
        assertEquals(2, reads)
        assertEquals(CommunityScreen.DETAILS, vm.state.value.screen)
        vm.close()
    }

    @Test
    fun reentryRevalidatesLoadedPagesWithoutCollapsingVisibleRows() = runTest(dispatcher) {
        val next = object : CatalogCursor {}
        val fresh = object : CatalogCursor {}
        val second = design.copy(id = "second")
        val changed = second.copy(title = "Current title")
        val calls = mutableListOf<CatalogCursor?>()
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                calls += cursor
                return when (calls.size) {
                    1 -> CatalogPage(listOf(design), next)
                    2 -> CatalogPage(listOf(second), null)
                    3 -> CatalogPage(listOf(design), fresh)
                    else -> CatalogPage(listOf(changed), null)
                }
            }
        }
        val vm = CommunityViewModel(repo, social)
        vm.ensureLoaded()
        runCurrent()
        vm.loadMore()
        runCurrent()
        vm.ensureLoaded(refreshOnEntry = true)
        assertTrue(vm.state.value.gallery.refreshing)
        assertEquals(listOf(design, second), vm.state.value.gallery.designs)
        runCurrent()
        assertEquals(listOf(null, next, null, fresh), calls)
        assertEquals(listOf(design, changed), vm.state.value.gallery.designs)
        assertFalse(vm.state.value.gallery.refreshing)
        vm.close()
    }

    @Test fun ordinaryEntryKeepsLoadedWindowAndManualRefreshUpdatesOnlyChangedCards() = runTest(dispatcher) {
        val cursor = object : CatalogCursor {}
        val second = design.copy(id = "second")
        val changed = second.copy(rating = 5)
        val pending = CompletableDeferred<CatalogPage>()
        var calls = 0
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                return when (++calls) {
                    1 -> CatalogPage(listOf(design), cursor ?: nextCursor)
                    2 -> CatalogPage(listOf(second), null)
                    3 -> pending.await()
                    else -> CatalogPage(listOf(changed), null)
                }
            }
            private val nextCursor = cursor
        }
        val vm = CommunityViewModel(repo, social)
        vm.ensureLoaded(); runCurrent()
        vm.loadMore(); runCurrent()
        vm.ensureCardStar(design.id, inGallery = true)
        vm.ensureCardStar(second.id, inGallery = true)
        runCurrent()
        val initial = vm.state.value
        repeat(3) { vm.ensureLoaded(); vm.ensureHomeLoaded(); runCurrent() }
        assertEquals(2, calls)
        assertEquals(initial, vm.state.value)
        vm.refresh(); runCurrent()
        assertEquals(listOf(design, second), vm.state.value.gallery.designs)
        assertEquals(initial.homeStars, vm.state.value.homeStars)
        assertEquals(GalleryLoadState.Ready, vm.state.value.gallery.loadState)
        pending.complete(CatalogPage(listOf(design), cursor)); runCurrent()
        assertEquals(listOf(design, changed), vm.state.value.gallery.designs)
        assertEquals(initial.homeStars[design.id], vm.state.value.homeStars[design.id])
        assertFalse(vm.state.value.homeStars.containsKey(second.id))
        assertFalse(vm.state.value.gallery.refreshing)
        vm.close()
        assertEquals(CommunityUiState(), vm.state.value)
    }

    @Test fun liveVisibleReconciliationConflatesUnchangedAndAppliesExternalChanges() = runTest(dispatcher) {
        var reads = 0
        var remote = design
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                reads++
                return CatalogPage(listOf(remote), null)
            }
        }
        val vm = CommunityViewModel(repo, social)
        vm.ensureLoaded(); runCurrent()
        vm.ensureCardStar(design.id, inGallery = true); runCurrent()
        val initial = vm.state.value
        vm.setGalleryVisible(true)
        vm.reconcileVisible()
        assertSame(initial, vm.state.value)
        remote = design.copy(rating = 9)
        vm.reconcileVisible()
        assertEquals(listOf(remote), vm.state.value.gallery.designs)
        assertEquals(GalleryLoadState.Ready, vm.state.value.gallery.loadState)
        assertFalse(vm.state.value.gallery.refreshing)
        assertFalse(vm.state.value.homeStars.containsKey(design.id))
        vm.setGalleryVisible(false)
        vm.reconcileVisible()
        assertEquals(3, reads)
        vm.close()
        vm.setGalleryVisible(true)
        vm.reconcileVisible()
        assertEquals(3, reads)
        assertEquals(CommunityUiState(), vm.state.value)
    }

    @Test fun quietReconciliationCannotReplaceAnExplicitPaginationWindow() = runTest(dispatcher) {
        for (quietFinishesFirst in listOf(true, false)) {
            val next = object : CatalogCursor {}
            val third = object : CatalogCursor {}
            val second = design.copy(id = "second")
            val last = design.copy(id = "third")
            val quiet = CompletableDeferred<CatalogPage>()
            val paged = CompletableDeferred<CatalogPage>()
            var firstPageReads = 0
            val repo = object : CommunityCatalogRepository {
                override suspend fun loadIgnoredCreators() = emptySet<String>()
                override suspend fun loadPage(
                    query: CatalogQuery,
                    cursor: CatalogCursor?
                ): CatalogPage = when (cursor) {
                    null -> if (++firstPageReads == 1) {
                        CatalogPage(listOf(design), next)
                    } else quiet.await()
                    next -> paged.await()
                    third -> CatalogPage(listOf(last), null)
                    else -> error("Unexpected cursor")
                }
            }
            val vm = CommunityViewModel(repo, social)
            vm.ensureLoaded(); runCurrent()
            vm.setGalleryVisible(true)
            val read = launch { vm.reconcileVisible() }
            runCurrent()
            assertEquals(2, firstPageReads)
            vm.loadMore(); runCurrent()
            assertTrue(vm.state.value.loadingMore)
            val completeQuiet = {
                quiet.complete(CatalogPage(listOf(design.copy(title = "Stale")), null))
            }
            val completePage = { paged.complete(CatalogPage(listOf(second), third)) }
            if (quietFinishesFirst) {
                completeQuiet(); runCurrent()
                assertEquals(listOf(design), vm.state.value.gallery.designs)
                assertTrue(vm.state.value.loadingMore)
                completePage(); runCurrent()
            } else {
                completePage(); runCurrent()
                completeQuiet(); runCurrent()
            }
            read.join()
            assertEquals(listOf(design, second), vm.state.value.gallery.designs)
            assertFalse(vm.state.value.loadingMore)
            assertTrue(vm.state.value.canLoadMore)
            vm.loadMore(); runCurrent()
            assertEquals(listOf(design, second, last), vm.state.value.gallery.designs)
            assertFalse(vm.state.value.canLoadMore)
            vm.close()
        }
    }

    @Test fun absentExpertOptInDoesNotReadExpertCatalog() = runTest(dispatcher) {
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), social)
        vm.collection(CatalogCollection.EXPERT)
        runCurrent()
        assertEquals(CommunityUiState(), vm.state.value)
    }

    @Test fun pagingAndSessionReset() = runTest(dispatcher) {
        val designs = (1..25).map { design.copy(id=it.toString(),rating=it) }
        val vm = CommunityViewModel(InMemoryGalleryRepository(designs),social)
        vm.refresh(); runCurrent()
        assertEquals(20,vm.state.value.gallery.designs.size)
        assertTrue(vm.state.value.canLoadMore)
        vm.loadMore(); vm.loadMore(); runCurrent()
        assertEquals(25,vm.state.value.gallery.designs.size)
        assertFalse(vm.state.value.canLoadMore)
        vm.resetSession()
        assertEquals(CommunityUiState(),vm.state.value)
    }

    @Test fun cancelledRefreshCannotRestoreClearedSession() = runTest(dispatcher) {
        val pending = CompletableDeferred<CatalogPage>()
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery,cursor: CatalogCursor?) = pending.await()
        }
        val vm = CommunityViewModel(repo,social)
        vm.refresh(); runCurrent()
        assertEquals(GalleryLoadState.Loading,vm.state.value.gallery.loadState)
        vm.resetSession()
        pending.complete(CatalogPage(listOf(design),null)); runCurrent()
        assertEquals(CommunityUiState(),vm.state.value)
    }

    @Test fun closedSessionRejectsLateUiCallbacksAndCannotReload() = runTest(dispatcher) {
        var loads = 0
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery,cursor: CatalogCursor?): CatalogPage {
                loads++
                return CatalogPage(listOf(design),null)
            }
        }
        val vm = CommunityViewModel(repo,social)
        vm.refresh(); runCurrent()
        vm.select("a"); runCurrent()
        vm.close()
        vm.refresh(); vm.loadMore(); vm.search("stale")
        vm.category(CommunityCategory.CLASSIC); vm.order(CatalogOrder.POPULAR)
        vm.select("a"); vm.star(true); vm.comment("stale"); vm.deleteComment()
        vm.openPublish(); vm.publication(PublicationDraft(title="stale")); vm.back()
        runCurrent()
        assertEquals(1,loads)
        assertEquals(CommunityUiState(),vm.state.value)
    }

    @Test fun closedSessionDiscardsNonCooperativeLateResponse() = runTest(dispatcher) {
        val pending = CompletableDeferred<CatalogPage>()
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery,cursor: CatalogCursor?) =
                withContext(NonCancellable) { pending.await() }
        }
        val vm = CommunityViewModel(repo,social)
        vm.refresh(); runCurrent()
        vm.close()
        pending.complete(CatalogPage(listOf(design),null)); runCurrent()
        assertEquals(CommunityUiState(),vm.state.value)
        vm.refresh(); runCurrent()
        assertEquals(CommunityUiState(),vm.state.value)
    }

    @Test fun categoryRefreshKeepsControlsAndReusesSessionPage() = runTest(dispatcher) {
        val pending = CompletableDeferred<CatalogPage>()
        var loads = 0
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                loads++
                return when (loads) {
                    1 -> CatalogPage(listOf(design), null)
                    2 -> CatalogPage(emptyList(), null)
                    else -> pending.await()
                }
            }
        }
        val vm = CommunityViewModel(repo, social)
        vm.ensureLoaded(); runCurrent()
        vm.ensureLoaded(); runCurrent()
        assertEquals(1, loads)
        vm.category(CommunityCategory.MINIMAL); runCurrent()
        vm.category(null); runCurrent()
        assertEquals(GalleryLoadState.Ready, vm.state.value.gallery.loadState)
        assertTrue(vm.state.value.gallery.refreshing)
        assertEquals(listOf(design), vm.state.value.gallery.designs)
        vm.select(design.id)
        assertEquals(CommunityScreen.GALLERY, vm.state.value.screen)
        pending.complete(CatalogPage(emptyList(), null)); runCurrent()
        assertFalse(vm.state.value.gallery.refreshing)
        assertTrue(vm.state.value.gallery.designs.isEmpty())
        vm.close()
    }

    @Test fun homeDoesNotAutoRetryAndManualRetryLoadsOnceThenOpensTheDesign() = runTest(dispatcher) {
        val initial = CompletableDeferred<CatalogPage>()
        val retry = CompletableDeferred<CatalogPage>()
        var reads = 0
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                return if (++reads == 1) initial.await() else retry.await()
            }
        }
        val vm = CommunityViewModel(repo, social)
        val untouchedGallery = vm.state.value.gallery
        vm.ensureHomeLoaded()
        runCurrent()
        assertTrue(vm.state.value.homeLoading)
        assertEquals(1, reads)
        assertEquals(untouchedGallery, vm.state.value.gallery)
        assertNull(vm.state.value.homeFailure)
        initial.completeExceptionally(CommunityOperationException(CommunityFailure.CONNECTION, IllegalStateException()))
        runCurrent()
        assertEquals(CommunityFailure.CONNECTION, vm.state.value.homeFailure)
        vm.ensureHomeLoaded()
        runCurrent()
        assertEquals(1, reads)

        vm.retryHome()
        vm.retryHome()
        runCurrent()
        assertTrue(vm.state.value.homeLoading)
        assertEquals(2, reads)
        retry.complete(CatalogPage(listOf(design), null))
        runCurrent()
        assertFalse(vm.state.value.homeLoading)
        assertNull(vm.state.value.homeFailure)
        assertEquals(listOf(design), vm.state.value.homeCatalog)
        vm.selectFromHome(design.id)
        runCurrent()
        assertEquals(CommunityScreen.DETAILS, vm.state.value.screen)
        vm.close()
    }

    @Test fun homeRequestFailurePreservesOpenDraftAndFilteredGallery() = runTest(dispatcher) {
        val repo = object : CommunityCatalogRepository {
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                if (query == CatalogQuery()) {
                    throw CommunityOperationException(CommunityFailure.CONNECTION, IllegalStateException())
                }
                return CatalogPage(listOf(design), null)
            }
        }
        val vm = CommunityViewModel(repo, social)
        vm.category(CommunityCategory.CLASSIC)
        runCurrent()
        vm.search("Arrow")
        vm.openPublish()
        val draft = PublicationDraft(title = "Kept draft")
        vm.publication(draft)
        val before = vm.state.value
        vm.ensureHomeLoaded()
        runCurrent()
        assertEquals(before.copy(homeFailure = CommunityFailure.CONNECTION), vm.state.value)
        vm.close()
    }

    @Test fun homeKeepsOnlyPublicCacheWhenRefreshFails() = runTest(dispatcher) {
        for (publicCatalog in listOf(true, false)) {
            var failReads = false
            val repo = object : CommunityCatalogRepository {
                override suspend fun loadIgnoredCreators() = emptySet<String>()
                override suspend fun isPublicCatalog() = publicCatalog
                override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
                    if (failReads) {
                        throw CommunityOperationException(CommunityFailure.CONNECTION, IllegalStateException())
                    }
                    return CatalogPage(listOf(design), null)
                }
            }
            val vm = CommunityViewModel(repo, social)
            vm.ensureLoaded()
            runCurrent()
            failReads = true
            vm.refresh()
            runCurrent()
            assertEquals(CommunityFailure.CONNECTION, vm.state.value.homeFailure)
            assertEquals(listOf(design).takeIf { publicCatalog }, vm.state.value.homeCatalog)
            vm.retryHome()
            runCurrent()
            assertEquals(listOf(design).takeIf { publicCatalog }, vm.state.value.homeCatalog)
            vm.close()
        }
    }

    @Test fun homeSharesFirstPageAndClearsOnReset() = runTest(dispatcher) {
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), social)
        vm.refresh(); runCurrent()
        assertEquals(listOf(design), vm.state.value.homeCatalog)
        vm.category(CommunityCategory.MINIMAL); runCurrent()
        assertTrue(vm.state.value.gallery.designs.isEmpty())
        assertEquals(listOf(design), vm.state.value.homeCatalog)
        vm.selectFromHome(design.id); runCurrent()
        assertEquals(CommunityScreen.DETAILS, vm.state.value.screen)
        vm.close()
        assertNull(vm.state.value.homeCatalog)
    }

    @Test fun selectionStarAndBack() = runTest(dispatcher) {
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)),social)
        vm.refresh(); runCurrent()
        vm.select("a"); runCurrent()
        assertEquals(CommunityScreen.DETAILS,vm.state.value.screen)
        vm.star(true); runCurrent()
        assertEquals(2,vm.state.value.gallery.designs.single().rating)
        assertTrue(requireNotNull(vm.state.value.social).starred)
        assertEquals(true, vm.state.value.homeStars[design.id])
        assertEquals(2, vm.state.value.homeCatalog?.single()?.rating)
        vm.back()
        assertNull(vm.state.value.social)
        assertNull(vm.state.value.gallery.selectedDesignId)
        vm.resetSession()
    }

    @Test
    fun detailClearsPendingCardReadAndReopensFromCache() = runTest(dispatcher) {
        val delayedCard = CompletableDeferred<DesignSocialState>()
        var reads = 0
        val repository = object : CommunitySocialRepository by social {
            override suspend fun loadStar(designId: String) = delayedCard.await()
            override suspend fun loadSocial(designId: String): DesignSocialState {
                reads++
                return social.loadSocial(designId)
            }
        }
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), repository)
        vm.ensureLoaded()
        runCurrent()
        vm.ensureCardStar(design.id, inGallery = true)
        runCurrent()
        assertTrue(design.id in vm.state.value.homeStarChecking)
        vm.select(design.id)
        runCurrent()
        assertTrue(vm.state.value.homeStarChecking.isEmpty())
        assertFalse(requireNotNull(vm.state.value.social).starred)
        vm.back()
        vm.select(design.id)
        runCurrent()
        assertEquals(1, reads)
        assertNotNull(vm.state.value.social)
        assertEquals(listOf(design), vm.state.value.gallery.designs)
        vm.resetSession()
        assertNull(vm.state.value.social)
        assertTrue(vm.state.value.homeStarChecking.isEmpty())
        vm.close()
    }

    @Test
    fun unresolvedCardHydrationTimesOutWithoutInventingVoteAndCanReconcile() = runTest(dispatcher) {
        val delayed = CompletableDeferred<DesignSocialState>()
        var reads = 0
        var writes = 0
        val repository = object : CommunitySocialRepository by social {
            override suspend fun loadStar(designId: String): DesignSocialState {
                reads++
                return if (reads == 1) delayed.await() else social.loadSocial(designId)
            }
            override suspend fun setStar(designId: String, starred: Boolean): DesignSocialState {
                writes++
                return social.setStar(designId, starred)
            }
        }
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), repository)
        vm.ensureLoaded()
        runCurrent()
        vm.ensureCardStar(design.id, inGallery = true)
        runCurrent()
        assertTrue(design.id in vm.state.value.homeStarChecking)
        advanceTimeBy(10_001)
        runCurrent()
        assertTrue(vm.state.value.homeStarChecking.isEmpty())
        assertTrue(design.id in vm.state.value.homeStarFailures)
        assertEquals(1, vm.state.value.gallery.designs.single().rating)
        assertEquals(0, writes)
        vm.ensureCardStar(design.id, inGallery = true)
        runCurrent()
        assertEquals(1, reads)
        vm.toggleGalleryStar(design.id)
        runCurrent()
        assertEquals(2, reads)
        assertEquals(1, writes)
        assertEquals(true, vm.state.value.homeStars[design.id])
        assertTrue(vm.state.value.homeStarFailures.isEmpty())
        vm.close()
    }

    @Test fun cardStarKeepsCountUntilStorageConfirmsAndFailureIsScoped() = runTest(dispatcher) {
        val pending = CompletableDeferred<DesignSocialState>()
        val failing = object : CommunitySocialRepository by social {
            override suspend fun setStar(designId: String, starred: Boolean) = pending.await()
        }
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), failing)
        vm.ensureLoaded(); runCurrent()
        vm.ensureCardStar(design.id); runCurrent()
        assertEquals(false, vm.state.value.homeStars[design.id])
        vm.toggleHomeStar(design.id); runCurrent()
        assertEquals(false, vm.state.value.homeStars[design.id])
        assertEquals(1, vm.state.value.gallery.designs.single().rating)
        assertEquals(1, vm.state.value.homeCatalog?.single()?.rating)
        assertTrue(design.id in vm.state.value.homeStarBusy)
        pending.completeExceptionally(IllegalStateException("offline")); runCurrent()
        assertEquals(false, vm.state.value.homeStars[design.id])
        assertEquals(1, vm.state.value.gallery.designs.single().rating)
        assertEquals(1, vm.state.value.homeCatalog?.single()?.rating)
        assertTrue(vm.state.value.homeStarBusy.isEmpty())
        assertEquals(setOf(design.id), vm.state.value.homeStarFailures)
        assertFalse(vm.state.value.actionFailed)
        vm.close()
    }

    @Test fun retryAfterLostAcknowledgementDoesNotUndoTheSavedStar() = runTest(dispatcher) {
        var saved = false
        val requests = mutableListOf<Boolean>()
        val remote = object : CommunitySocialRepository by social {
            override suspend fun loadStar(designId: String) =
                DesignSocialState(designId, "creator", "viewer", if (saved) 2 else 1, saved)
            override suspend fun setStar(designId: String, starred: Boolean): DesignSocialState {
                requests += starred
                saved = starred
                if (requests.size == 1) throw IllegalStateException("Acknowledgement lost")
                return loadStar(designId)
            }
        }
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), remote)
        vm.ensureLoaded()
        runCurrent()
        vm.toggleHomeStar(design.id)
        runCurrent()
        assertEquals(setOf(design.id), vm.state.value.homeStarFailures)
        vm.toggleHomeStar(design.id)
        runCurrent()
        assertEquals(listOf(true, true), requests)
        assertEquals(2, vm.state.value.gallery.designs.single().rating)
        assertTrue(vm.state.value.homeStarFailures.isEmpty())
        vm.close()
    }

    @Test
    fun authoritativeDetailClearsOldCardRetryBeforeNextIntentionalToggle() = runTest(dispatcher) {
        var saved = false
        val requests = mutableListOf<Boolean>()
        val remote = object : CommunitySocialRepository by social {
            override suspend fun loadStar(designId: String) =
                DesignSocialState(designId, "creator", "viewer", if (saved) 2 else 1, saved)

            override suspend fun loadSocial(designId: String) = loadStar(designId)

            override suspend fun setStar(designId: String, starred: Boolean): DesignSocialState {
                requests += starred
                saved = starred
                if (requests.size == 1) throw IllegalStateException("Acknowledgement lost")
                return loadStar(designId)
            }
        }
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), remote)
        vm.ensureLoaded()
        runCurrent()
        vm.toggleHomeStar(design.id)
        runCurrent()
        assertTrue(design.id in vm.state.value.homeStarFailures)
        vm.select(design.id)
        runCurrent()
        assertTrue(requireNotNull(vm.state.value.social).starred)
        vm.star(false)
        runCurrent()
        vm.star(true)
        runCurrent()
        assertEquals(true, vm.state.value.homeStars[design.id])
        vm.back()
        vm.toggleGalleryStar(design.id)
        runCurrent()
        assertEquals(listOf(true, false, true, false), requests)
        assertEquals(false, vm.state.value.homeStars[design.id])
        assertTrue(vm.state.value.homeStarFailures.isEmpty())
        vm.close()
    }

    @Test fun committedDetailVoteSurvivesOptionalReadFailureAndKeepsReaction() = runTest(dispatcher) {
        var detailReads = 0
        val committed = DesignSocialState(design.id, design.creatorId, "viewer", 2, true)
        val withReaction = social.loadSocial(design.id).copy(reaction = "🔥", reactionsAvailable = true)
        val failing = object : CommunitySocialRepository by social {
            override suspend fun setStar(designId: String, starred: Boolean) = committed
            override suspend fun loadSocial(designId: String): DesignSocialState {
                if (++detailReads == 1) return withReaction
                throw IllegalStateException("Optional read unavailable")
            }
        }
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), failing)
        vm.ensureLoaded()
        runCurrent()
        vm.select(design.id)
        runCurrent()
        vm.star(true)
        runCurrent()
        assertEquals(2, detailReads)
        assertEquals(2, vm.state.value.social?.rating)
        assertEquals(true, vm.state.value.social?.starred)
        assertEquals("🔥", vm.state.value.social?.reaction)
        assertFalse(vm.state.value.actionFailed)
        vm.close()
    }

    @Test fun detailRefreshUsesExtrasWithoutOverwritingCommittedVoteOrOtherUsersVotes() =
        runTest(dispatcher) {
            val stale = social.loadSocial(design.id).copy(rating = 5, starred = false)
            var detailReads = 0
            val remote = object : CommunitySocialRepository by social {
                override suspend fun setStar(designId: String, starred: Boolean) =
                    stale.copy(rating = if (starred) 6 else 5, starred = starred)

                override suspend fun loadSocial(designId: String): DesignSocialState {
                    return when (++detailReads) {
                        1 -> stale
                        2 -> stale.copy(
                            reaction = "🔥",
                            reactionCounts = mapOf("🔥" to 2),
                            reactionsAvailable = true,
                        )
                        else -> stale.copy(rating = 6, starred = true)
                    }
                }
            }
            val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), remote)
            vm.ensureLoaded(); runCurrent()
            vm.select(design.id); runCurrent()
            vm.star(true); runCurrent()
            assertEquals(6, vm.state.value.social?.rating)
            assertEquals(true, vm.state.value.social?.starred)
            assertEquals("🔥", vm.state.value.social?.reaction)
            assertEquals(mapOf("🔥" to 2), vm.state.value.social?.reactionCounts)
            assertEquals(6, vm.state.value.gallery.designs.single().rating)
            assertEquals(6, vm.state.value.homeCatalog?.single()?.rating)
            assertEquals(true, vm.state.value.homeStars[design.id])
            vm.back()
            vm.select(design.id)
            runCurrent()
            assertEquals(2, detailReads)
            assertEquals("🔥", vm.state.value.social?.reaction)
            assertEquals(mapOf("🔥" to 2), vm.state.value.social?.reactionCounts)
            vm.star(false); runCurrent()
            assertEquals(5, vm.state.value.social?.rating)
            assertEquals(false, vm.state.value.social?.starred)
            assertEquals(5, vm.state.value.gallery.designs.single().rating)
            assertEquals(false, vm.state.value.homeStars[design.id])
            assertFalse(vm.state.value.actionFailed)
            assertEquals(3, detailReads)
            vm.close()
        }

    @Test fun lateStarExtrasCannotOverwriteNewerUnstarOrItsReaction() = runTest(dispatcher) {
        val late = CompletableDeferred<DesignSocialState>()
        val initial = social.loadSocial(design.id)
        var reads = 0
        val remote = object : CommunitySocialRepository by social {
            override suspend fun loadSocial(designId: String): DesignSocialState = when (++reads) {
                1 -> initial
                2 -> late.await()
                else -> initial.copy(reaction = "🔥", reactionsAvailable = true)
            }
        }
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), remote)
        vm.ensureLoaded(); runCurrent()
        vm.select(design.id); runCurrent()
        vm.star(true); runCurrent()
        assertEquals(true, vm.state.value.social?.starred)
        vm.star(false); runCurrent()
        assertEquals(false, vm.state.value.social?.starred)
        assertEquals("🔥", vm.state.value.social?.reaction)
        late.complete(initial.copy(starred = true, rating = 2, reaction = null))
        runCurrent()
        assertEquals(false, vm.state.value.social?.starred)
        assertEquals(1, vm.state.value.social?.rating)
        assertEquals("🔥", vm.state.value.social?.reaction)
        vm.close()
    }

    @Test fun guestNeverHydratesOrWritesStars() = runTest(dispatcher) {
        var calls = 0
        val tracked = object : CommunitySocialRepository by social {
            override suspend fun loadSocial(designId: String): DesignSocialState {
                calls++
                return social.loadSocial(designId)
            }
        }
        val vm = CommunityViewModel(InMemoryGalleryRepository(listOf(design)), tracked, canInteract = false)
        vm.ensureLoaded(); runCurrent()
        vm.ensureCardStar(design.id); vm.toggleHomeStar(design.id); runCurrent()
        assertEquals(0, calls)
        assertTrue(vm.state.value.homeStars.isEmpty())
        vm.close()
    }

    @Test fun publicationRequiresFreshConsentAfterChange() = runTest(dispatcher) {
        val vm = CommunityViewModel(InMemoryGalleryRepository(emptyList()),social)
        vm.openPublish()
        val draft = PublicationDraft(LocalPublicationSource("local","Arrow"),"Arrow",confirmedPublic=true)
        vm.publication(draft)
        assertFalse(vm.state.value.publication.confirmedPublic)
        vm.publication(vm.state.value.publication.copy(confirmedPublic=true))
        assertNotNull(publicationRequest(vm.state.value.publication))
        vm.publication(vm.state.value.publication.copy(title="Changed"))
        assertNull(publicationRequest(vm.state.value.publication))
        vm.back()
        assertEquals(PublicationDraft(),vm.state.value.publication)
    }
}
