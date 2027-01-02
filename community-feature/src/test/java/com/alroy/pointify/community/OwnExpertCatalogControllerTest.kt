package com.alroy.pointify.community

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OwnExpertCatalogControllerTest {
    private val dispatcher = StandardTestDispatcher()
    private val owner = "verified-owner"
    private val first = GalleryDesign(
        "first", owner, "Creator", "Arrow", "", CommunityCategory.CLASSIC, 1,
        expertMime = "image/png",
    )

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun teardown() {
        Dispatchers.resetMain()
    }

    @Test
    fun sameOwnerRefreshKeepsLoadedWindowAndReconcilesConfirmedChange() = runTest(dispatcher) {
        val next = object : CatalogCursor {}
        val second = first.copy(id = "second")
        val updated = second.copy(title = "Current")
        val blocked = CompletableDeferred<CatalogPage>()
        var calls = 0
        val repository = object : CommunityCatalogRepository {
            override val supportsOwnerExpertCatalog = true
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage =
                error("Profile must not query public gallery")
            override suspend fun loadOwnerExpertPage(owner: String, cursor: CatalogCursor?): CatalogPage {
                assertEquals(this@OwnExpertCatalogControllerTest.owner, owner)
                return when (++calls) {
                    1 -> CatalogPage(listOf(first), next)
                    2 -> CatalogPage(listOf(second), null)
                    3 -> blocked.await()
                    else -> CatalogPage(listOf(updated), null)
                }
            }
        }
        val controller = OwnExpertCatalogController(repository, owner)
        controller.refresh(); runCurrent()
        controller.loadMore(); runCurrent()
        controller.publicationsChanged(); runCurrent()
        assertEquals(listOf(first, second), controller.state.value.items)
        assertTrue(controller.state.value.loaded)
        blocked.complete(CatalogPage(listOf(first), next)); runCurrent()
        assertEquals(4, calls)
        assertEquals(listOf(first, updated), controller.state.value.items)
        controller.close()
        assertEquals(OwnExpertCatalogState(), controller.state.value)
    }

    @Test
    fun quietOwnerReadKeepsEqualStateAndAppliesExternalChange() = runTest(dispatcher) {
        var remote = first
        var reads = 0
        val repository = object : CommunityCatalogRepository {
            override val supportsOwnerExpertCatalog = true
            override suspend fun loadIgnoredCreators() = emptySet<String>()
            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage =
                error("Profile must not query public gallery")
            override suspend fun loadOwnerExpertPage(owner: String, cursor: CatalogCursor?): CatalogPage {
                assertEquals(this@OwnExpertCatalogControllerTest.owner, owner)
                reads++
                return CatalogPage(listOf(remote), null)
            }
        }
        val controller = OwnExpertCatalogController(repository, owner)
        controller.refresh(); runCurrent()
        val initial = controller.state.value
        controller.reconcileVisible()
        org.junit.Assert.assertSame(initial, controller.state.value)
        remote = first.copy(title = "Remote change")
        controller.reconcileVisible()
        assertEquals(listOf(remote), controller.state.value.items)
        assertTrue(!controller.state.value.busy)
        controller.close()
        controller.reconcileVisible()
        assertEquals(3, reads)
        assertEquals(OwnExpertCatalogState(), controller.state.value)
    }

    @Test
    fun connectionLossKeepsOnlyLastVerifiedRowsUntilSuccessfulRetry() = runTest(dispatcher) {
        var fail = false
        var remote = listOf(first)
        val repository = object : CommunityCatalogRepository {
            override val supportsOwnerExpertCatalog = true

            override suspend fun loadIgnoredCreators() = emptySet<String>()

            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage =
                error("Profile must not query the public gallery")

            override suspend fun loadOwnerExpertPage(owner: String, cursor: CatalogCursor?): CatalogPage {
                assertEquals(this@OwnExpertCatalogControllerTest.owner, owner)
                if (fail) throw CommunityOperationException(CommunityFailure.CONNECTION, IllegalStateException("Offline"))
                return CatalogPage(remote, null)
            }
        }
        val controller = OwnExpertCatalogController(repository, owner)
        fail = true
        controller.refresh(); runCurrent()
        assertEquals(CommunityFailure.CONNECTION, controller.state.value.failure)
        assertTrue(!controller.state.value.loaded)
        assertTrue(controller.state.value.items.isEmpty())
        fail = false
        controller.refresh(); runCurrent()
        assertEquals(listOf(first), controller.state.value.items)
        fail = true
        controller.reconcileVisible()
        assertEquals(listOf(first), controller.state.value.items)
        assertEquals(CommunityFailure.CONNECTION, controller.state.value.failure)
        assertTrue(!controller.state.value.canLoadMore)
        controller.refresh(); runCurrent()
        assertEquals(listOf(first), controller.state.value.items)
        assertEquals(CommunityFailure.CONNECTION, controller.state.value.failure)
        fail = false
        remote = emptyList()
        controller.refresh(); runCurrent()
        assertEquals(OwnExpertCatalogState(loaded = true), controller.state.value)
        controller.close()
        assertEquals(OwnExpertCatalogState(), controller.state.value)
    }

    @Test
    fun refreshUsesOwnerAndCursorAndRejectsForeignData() = runTest(dispatcher) {
        val next = object : CatalogCursor {}
        val second = first.copy(id = "second")
        val reads = mutableListOf<CatalogCursor?>()
        val repository = object : CommunityCatalogRepository {
            override val supportsOwnerExpertCatalog = true

            override suspend fun loadIgnoredCreators() = emptySet<String>()

            override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage =
                error("Profile must not query the public gallery")

            override suspend fun loadOwnerExpertPage(owner: String, cursor: CatalogCursor?): CatalogPage {
                assertEquals(this@OwnExpertCatalogControllerTest.owner, owner)
                reads += cursor
                return when (reads.size) {
                    1 -> CatalogPage(listOf(first), next)
                    2 -> CatalogPage(listOf(second), null)
                    else -> CatalogPage(listOf(first.copy(creatorId = "other-owner")), null)
                }
            }
        }
        val controller = OwnExpertCatalogController(repository, owner)
        controller.refresh()
        controller.refresh()
        runCurrent()
        assertEquals(listOf(first), controller.state.value.items)
        assertTrue(controller.state.value.canLoadMore)
        controller.loadMore()
        runCurrent()
        assertEquals(listOf(first, second), controller.state.value.items)
        controller.refresh()
        runCurrent()
        assertEquals(listOf(null, next, null), reads)
        assertNotNull(controller.state.value.failure)
        assertTrue(controller.state.value.items.isEmpty())
        controller.close()
        controller.refresh()
        runCurrent()
        assertEquals(3, reads.size)
        assertEquals(OwnExpertCatalogState(), controller.state.value)
    }
}
