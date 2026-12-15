package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CommunityPointer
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
                draftPublishRevision = "revision-one"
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
