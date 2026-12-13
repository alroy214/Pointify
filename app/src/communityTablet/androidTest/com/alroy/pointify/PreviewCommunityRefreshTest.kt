package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CatalogCursor
import com.alroy.pointify.community.CatalogOrder
import com.alroy.pointify.community.CatalogPage
import com.alroy.pointify.community.CatalogQuery
import com.alroy.pointify.community.CommunityCatalogRepository
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityFailure
import com.alroy.pointify.community.CommunityOperationException
import com.alroy.pointify.community.CommunityScreenHost
import com.alroy.pointify.community.CommunitySocialRepository
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.CreatorProfile
import com.alroy.pointify.community.R as CommunityR
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class PreviewCommunityRefreshTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun refreshIsSeparateFromSortingAndReusesTheActiveQuery() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = CatalogFixture()
        val vm = CommunityViewModel(source, SocialFixture(), canInteract = false)
        try {
            compose.setContent {
                MaterialTheme {
                    CommunityScreenHost(
                        controller = vm,
                        onChooseSource = {},
                        onPublish = {},
                        onOpenLocalPreview = {},
                        onReportDesign = {},
                        preview = { _, _ -> },
                        allowPublish = false
                    )
                }
            }
            val sort = context.getString(CommunityR.string.community_sort)
            val refresh = context.getString(CommunityR.string.community_refresh_designs)
            val search = context.getString(CommunityR.string.community_search_loaded)
            compose.onNodeWithText(sort).performClick()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_newest)
            ).assertIsDisplayed()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_refresh)
            ).assertDoesNotExist()
            compose.onNodeWithText(refresh).assertDoesNotExist()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_popular)
            ).performClick()
            compose.onNodeWithText(context.getString(CommunityR.string.community_category_classic))
                .performClick()
            compose.onNodeWithText(search).performTextReplacement("arrows")
            val pending = CompletableDeferred<CatalogPage>()
            compose.runOnIdle { source.pending = pending }
            compose.onNodeWithContentDescription(refresh).assertIsEnabled().performClick()
            compose.onNodeWithContentDescription(refresh).assertIsNotEnabled()
            compose.runOnIdle {
                assertEquals(
                    CatalogQuery(CommunityCategory.CLASSIC, CatalogOrder.POPULAR),
                    source.requests.last()
                )
                assertEquals("arrows", vm.state.value.gallery.filter.search)
                pending.complete(CatalogPage(emptyList(), null))
            }
            compose.onNodeWithContentDescription(refresh).assertIsEnabled()
        } finally {
            compose.runOnIdle { vm.close() }
        }
    }

    @Test
    fun failedCategoryLeavesFiltersAvailableAndAnotherCategoryCanRecover() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = CatalogFixture()
        val vm = CommunityViewModel(source, SocialFixture(), canInteract = false)
        try {
            compose.setContent {
                MaterialTheme {
                    CommunityScreenHost(
                        controller = vm,
                        onChooseSource = {},
                        onPublish = {},
                        onOpenLocalPreview = {},
                        onReportDesign = {},
                        preview = { _, _ -> },
                        allowPublish = false
                    )
                }
            }
            compose.onNodeWithText(context.getString(CommunityR.string.community_search_loaded))
                .performTextReplacement("arrow")
            compose.runOnIdle { source.failCategory = CommunityCategory.DEX }
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_category_dex)
            ).performClick()
            compose.onNodeWithText(context.getString(CommunityR.string.community_load_failed))
                .assertIsDisplayed()
            compose.onNodeWithText(context.getString(CommunityR.string.community_no_results))
                .assertDoesNotExist()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_sort)
            ).assertIsEnabled()
            compose.onNodeWithText(context.getString(CommunityR.string.community_search_loaded))
                .assertIsEnabled()

            val superseded = CompletableDeferred<CatalogPage>()
            compose.runOnIdle {
                source.pending = superseded
                source.pendingCategory = CommunityCategory.MINIMAL
            }
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_category_minimal)
            ).performClick()
            compose.onNodeWithText(context.getString(CommunityR.string.community_no_results))
                .assertDoesNotExist()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_category_classic)
            ).performClick()
            compose.runOnIdle {
                superseded.complete(CatalogPage(emptyList(), null))
                assertEquals(CommunityCategory.CLASSIC, vm.state.value.gallery.filter.category)
                assertEquals("arrow", vm.state.value.gallery.filter.search)
            }
            compose.onNodeWithText(context.getString(CommunityR.string.community_no_results))
                .assertIsDisplayed()
            compose.onNodeWithText(context.getString(CommunityR.string.community_load_failed))
                .assertDoesNotExist()
        } finally {
            compose.runOnIdle { vm.close() }
        }
    }

    private class CatalogFixture : CommunityCatalogRepository {
        var pending: CompletableDeferred<CatalogPage>? = null
        var pendingCategory: CommunityCategory? = null
        var failCategory: CommunityCategory? = null
        val requests = mutableListOf<CatalogQuery>()
        override suspend fun loadIgnoredCreators() = emptySet<String>()
        override suspend fun loadPage(query: CatalogQuery, cursor: CatalogCursor?): CatalogPage {
            requests += query
            if (failCategory != null && query.category == failCategory) {
                throw CommunityOperationException(
                    CommunityFailure.CONNECTION,
                    IllegalStateException()
                )
            }
            return if (pendingCategory == null || query.category == pendingCategory) {
                pending?.await() ?: CatalogPage(emptyList(), null)
            } else {
                CatalogPage(emptyList(), null)
            }
        }
    }

    private class SocialFixture : CommunitySocialRepository {
        override suspend fun loadSocial(designId: String) = error("Unused")
        override suspend fun setStar(designId: String, starred: Boolean) = error("Unused")
        override suspend fun saveComment(designId: String, text: String) = error("Unused")
        override suspend fun deleteOwnComment(designId: String) = error("Unused")
        override suspend fun loadCreator(creatorId: String): CreatorProfile? = null
        override suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean) = Unit
    }
}
