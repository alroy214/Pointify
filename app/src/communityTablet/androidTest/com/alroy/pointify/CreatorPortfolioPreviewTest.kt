package com.alroy.pointify

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inspector.WindowInspector
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityModerationController
import com.alroy.pointify.community.CommunityModerationDialogs
import com.alroy.pointify.community.CommunityReportsRepository
import com.alroy.pointify.community.CommunityScreenHost
import com.alroy.pointify.community.CommunitySocialRepository
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.CreatorProfile
import com.alroy.pointify.community.DesignSocialState
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.InMemoryGalleryRepository
import com.alroy.pointify.community.ReportReason
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CreatorPortfolioPreviewTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun creatorRowOpensOnlyTheirDesignsAndBackKeepsTheOriginalDetail() {
        val first =
            GalleryDesign("first", "author", "", "First cursor", "", CommunityCategory.CLASSIC, 0)
        val same = first.copy(id = "same", title = "Same author cursor")
        val other = first.copy(
            id = "other",
            creatorId = "other author",
            title = "Different author cursor"
        )
        val catalog = InMemoryGalleryRepository(listOf(first, same, other))
        val gallery = CommunityViewModel(catalog, FixtureBridge)
        val moderation =
            CommunityModerationController(gallery, FixtureBridge, catalog, FixtureBridge, "viewer")
        try {
            compose.setContent {
                MaterialTheme {
                    CommunityScreenHost(
                        controller = gallery,
                        onChooseSource = {},
                        onPublish = {},
                        onReportDesign = {},
                        preview = { _, modifier -> Text("Cursor preview", modifier) },
                        onViewCreator = moderation::openCreator
                    )
                    CommunityModerationDialogs(
                        moderation,
                        preview = { _, modifier -> Text("Cursor preview", modifier) }
                    )
                }
            }
            compose.waitForIdle()
            compose.runOnIdle { gallery.select(first.id) }
            compose.onNodeWithTag("community-detail-creator").performScrollTo().performClick()
            compose.onNodeWithTag("community-creator-creations").assertIsDisplayed()
            compose.onNodeWithText(same.title).assertIsDisplayed()
            compose.onNodeWithText(other.title).assertDoesNotExist()
            compose.onNodeWithText(same.title).performClick()
            compose.onNodeWithTag("community-creator-creations").assertIsDisplayed()
            compose.onNodeWithTag("community-creator-back").assertHasClickAction().performClick()
            compose.onNodeWithText(same.title).assertIsDisplayed().assertHasClickAction()
            assertNativeBackClosesCreatorList(moderation)
            compose.onNodeWithTag("community-creator-creations").assertDoesNotExist()
            compose.onNodeWithTag("community-detail-creator").assertIsDisplayed()
            compose.onNodeWithText(first.title).assertIsDisplayed()
            compose.runOnIdle { gallery.back() }
            compose.onNodeWithText(other.title).assertIsDisplayed()
        } finally {
            compose.runOnIdle {
                moderation.close()
                gallery.close()
            }
        }
    }

    private data class BackEvidence(
        val creatorOpen: Boolean,
        val detailOpen: Boolean,
        val busy: Boolean,
        val visibleWindows: Int,
        val focusedWindows: Int
    )

    private fun backEvidence(moderation: CommunityModerationController): BackEvidence =
        compose.runOnIdle {
            val state = moderation.state.value
            val windows = WindowInspector.getGlobalWindowViews()
            BackEvidence(
                creatorOpen = state.creator != null,
                detailOpen = state.selectedCreationId != null,
                busy = state.busy,
                visibleWindows = windows.count { it.isShown },
                focusedWindows = windows.count { it.hasWindowFocus() }
            )
        }

    private fun assertNativeBackClosesCreatorList(moderation: CommunityModerationController) {
        // Keep a real Android Back, never replace it with a toolbar click or controller call.
        compose.waitForIdle()
        val before = backEvidence(moderation)
        assertTrue(
            "Native Back prerequisite: creator list restored; $before",
            before.creatorOpen && !before.detailOpen && !before.busy
        )
        injectBackKey()
        try {
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithTag(
                    "community-creator-creations"
                ).fetchSemanticsNodes().isEmpty()
            }
        } catch (failure: ComposeTimeoutException) {
            val after = backEvidence(moderation)
            throw AssertionError(
                "Native Back accepted but timed out: before=$before; after=$after",
                failure
            )
        }
    }

    private fun injectBackKey() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event =
                KeyEvent(
                    downTime,
                    SystemClock.uptimeMillis(),
                    action,
                    KeyEvent.KEYCODE_BACK,
                    0,
                    0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD,
                    0,
                    0,
                    InputDevice.SOURCE_KEYBOARD
                )
            assertTrue(
                "Android rejected the Back input event (action=$action)",
                automation.injectInputEvent(event, true)
            )
        }
    }

    private object FixtureBridge : CommunitySocialRepository, CommunityReportsRepository {
        override suspend fun loadSocial(designId: String) =
            DesignSocialState(designId, "author", "viewer", 0, false)

        override suspend fun setStar(designId: String, starred: Boolean) = loadSocial(designId)
        override suspend fun saveComment(designId: String, text: String) = loadSocial(designId)
        override suspend fun deleteOwnComment(designId: String) = loadSocial(designId)
        override suspend fun loadCreator(creatorId: String) =
            CreatorProfile(creatorId, "Creator", "", "cosmic_otter_0042")

        override suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean) = Unit
        override suspend fun reportDesign(designId: String, reason: ReportReason, details: String) =
            Unit
        override suspend fun reportComment(
            designId: String,
            authorId: String,
            reason: ReportReason,
            details: String
        ) = Unit
    }
}
