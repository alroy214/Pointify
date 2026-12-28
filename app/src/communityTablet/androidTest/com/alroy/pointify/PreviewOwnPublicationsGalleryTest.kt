package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CatalogCursor
import com.alroy.pointify.community.CatalogPage
import com.alroy.pointify.community.CommunityCatalogRepository
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.InMemoryGalleryRepository
import com.alroy.pointify.community.OwnExpertCatalogController
import com.alroy.pointify.community.OwnGalleryDelivery
import com.alroy.pointify.community.OwnPublication
import com.alroy.pointify.community.OwnPublicationsController
import com.alroy.pointify.community.OwnPublicationsPanel
import com.alroy.pointify.community.OwnPublicationsRepository
import com.alroy.pointify.community.PublicationStatus
import com.alroy.pointify.community.R as CommunityR
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

private val menuHitTarget = 48.dp

class PreviewOwnPublicationsGalleryTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun expertHeadingAppearsOnlyWhenTheOwnerHasDesigns() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val firstPage = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val emptyCatalog = InMemoryGalleryRepository(emptyList())
        val expertFixture = object : CommunityCatalogRepository by emptyCatalog {
            override suspend fun loadOwnerExpertPage(
                owner: String,
                cursor: CatalogCursor?
            ): CatalogPage = when (attempts.incrementAndGet()) {
                1 -> {
                    firstPage.await()
                    CatalogPage(emptyList(), null)
                }
                2 -> error("synthetic Expert catalog failure")
                else -> CatalogPage(
                    listOf(
                        GalleryDesign(
                            "expert-fixture",
                            owner,
                            "Fixture creator",
                            "Synthetic Expert",
                            "",
                            CommunityCategory.CLASSIC,
                            0,
                            null,
                            expertMime = "image/gif"
                        )
                    ),
                    null
                )
            }
        }
        val expert = OwnExpertCatalogController(expertFixture, "fixture-owner")
        val controller = OwnPublicationsController(
            PublicationFixture(),
            expertCatalog = expert,
            expertCatalogExpected = true
        )
        try {
            compose.setContent { MaterialTheme { OwnPublicationsPanel(controller, onBack = {}) } }
            compose.waitUntil(5_000) { expert.state.value.busy }
            assertExpertMessage(null)
            firstPage.complete(Unit)
            compose.waitUntil(5_000) { expert.state.value.loaded }
            assertExpertMessage(CommunityR.string.community_own_expert_empty)
            compose.runOnIdle { expert.refresh() }
            compose.waitUntil(5_000) { expert.state.value.failure != null }
            assertExpertMessage(CommunityR.string.community_own_expert_load_failed)
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_retry)
            ).performClick()
            compose.waitUntil(5_000) { expert.state.value.items.isNotEmpty() }
            assertExpertMessage(CommunityR.string.community_own_expert_published)
        } finally {
            compose.runOnIdle { controller.close() }
        }
    }

    private fun assertExpertMessage(expected: Int?) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val messages = listOf(
            CommunityR.string.community_own_expert_published,
            CommunityR.string.community_own_expert_unavailable,
            CommunityR.string.community_own_expert_load_failed,
            CommunityR.string.community_own_expert_empty,
            CommunityR.string.community_own_expert_stale
        )
        messages.forEach { message ->
            val node = compose.onNodeWithText(context.getString(message))
            if (message == expected) {
                node.performScrollTo().assertIsDisplayed()
            } else {
                node.assertDoesNotExist()
            }
        }
    }

    @Test
    fun ownerGalleryShowsAvailableThumbnailsAndHideStillRequiresConfirmation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = PublicationFixture()
        val controller = OwnPublicationsController(repository)
        try {
            compose.setContent {
                MaterialTheme {
                    OwnPublicationsPanel(controller, onBack = {}, preview = { design, _ ->
                        Text(design.pointer?.shape.orEmpty())
                    })
                }
            }
            compose.onNodeWithText("Arrow").performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription(
                context.getString(CommunityR.string.community_own_preview_unavailable)
            ).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(CommunityR.string.community_status_hidden))
                .performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription(
                context.getString(CommunityR.string.community_own_design_actions, "Hidden fixture")
            ).assertDoesNotExist()
            val hide = context.getString(CommunityR.string.community_hide_design)
            compose.onNodeWithContentDescription(
                context.getString(CommunityR.string.community_own_design_actions, "Draft fixture")
            ).performScrollTo().assertWidthIsEqualTo(menuHitTarget).performClick()
            compose.onNodeWithText(hide).performClick()
            compose.onNodeWithText(context.getString(CommunityR.string.community_hide_confirmation))
                .assertIsDisplayed()
            assertEquals(0, repository.hides.get())
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_cancel)
            ).performClick()
            assertEquals(0, repository.hides.get())
        } finally {
            compose.runOnIdle { controller.close() }
        }
    }

    @Test
    fun ownerDraftDetailPublishesOnlyTheSelectedRevisionAndShowsConfirmedStatus() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = PublicationFixture()
        val controller = OwnPublicationsController(repository)
        try {
            compose.setContent { MaterialTheme { OwnPublicationsPanel(controller, onBack = {}) } }
            compose.onNodeWithTag("community-own-design-fixture1").performScrollTo().performClick()
            compose.onNodeWithTag("community-own-design-detail").assertIsDisplayed()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_own_detail_not_published)
            )
                .assertIsDisplayed()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_own_detail_publish)
            ).performClick()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_own_detail_publishing)
            )
                .assertIsDisplayed()
            compose.runOnIdle { repository.published.complete(Unit) }
            compose.waitUntil(5_000) {
                controller.state.value.items.any {
                    it.id == "fixture1" &&
                        it.status == PublicationStatus.PUBLISHED
                }
            }
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_hide_design)
            ).assertIsDisplayed()
        } finally {
            compose.runOnIdle { controller.close() }
        }
    }

    @Test
    fun ownerGallerySyncIsExplicitForSelectedPublishedRegularOnlyAndReportsRealWake() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = PublicationFixture().also { it.published.complete(Unit) }
        val requested = AtomicInteger()
        val acknowledge = CompletableDeferred<Unit>()
        val controller = OwnPublicationsController(repository, recoverRegularGallery = { item ->
            check(item.id == "fixture1" && item.slot == 1 && item.incarnation == "100:1")
            requested.incrementAndGet()
            acknowledge.await()
            OwnGalleryDelivery.Accepted
        })
        try {
            compose.setContent { MaterialTheme { OwnPublicationsPanel(controller, onBack = {}) } }
            compose.onNodeWithTag("community-own-design-fixture1").performScrollTo().performClick()
            compose.onNodeWithTag("community-recover-gallery").assertIsDisplayed()
            assertEquals(0, requested.get())
            compose.onNodeWithTag("community-recover-gallery").performClick()
            compose.waitUntil(5_000) { requested.get() == 1 }
            compose.onNodeWithTag("community-recover-gallery").assertIsNotEnabled()
            compose.runOnIdle { acknowledge.complete(Unit) }
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_gallery_wake_accepted)
            ).assertIsDisplayed()
            compose.onNodeWithTag("community-recover-gallery").assertDoesNotExist()
            compose.onNodeWithText(
                context.getString(CommunityR.string.community_close)
            ).performClick()
            compose.onNodeWithTag("community-own-design-fixture2").performScrollTo().performClick()
            compose.onNodeWithTag("community-recover-gallery").assertDoesNotExist()
            assertEquals(1, requested.get())
            assertEquals(0, repository.hides.get())
        } finally {
            compose.runOnIdle { controller.close() }
        }
    }

    private class PublicationFixture : OwnPublicationsRepository {
        val hides = AtomicInteger()
        val published = CompletableDeferred<Unit>()
        override suspend fun loadOwnPublications() = listOf(
            OwnPublication(
                "fixture1",
                1,
                "Draft fixture",
                if (published.isCompleted) PublicationStatus.PUBLISHED else PublicationStatus.DRAFT,
                candidate(),
                draftPublishRevision = "revision-one",
                incarnation = "100:1",
                sourceRevision = "2026-01-01T00:00:00Z"
            ),
            OwnPublication("fixture2", 2, "Hidden fixture", PublicationStatus.HIDDEN)
        )

        override suspend fun hideOwnDesign(id: String) {
            hides.incrementAndGet()
        }

        override suspend fun publishOwnDraft(id: String, revision: String) {
            check(id == "fixture1" && revision == "revision-one")
            published.await()
        }

        @Suppress("MagicNumber")
        private fun candidate() =
            CommunityPointer("Arrow", -1, -16777216, 28.0, 1.5, 1.0, 0.16, 0.12)
    }
}
