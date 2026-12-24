package com.alroy.pointify.community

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
