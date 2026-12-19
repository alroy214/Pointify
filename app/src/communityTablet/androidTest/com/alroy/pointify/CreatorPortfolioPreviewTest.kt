package com.alroy.pointify

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Window
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.window.DialogWindowProvider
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
import java.util.concurrent.atomic.AtomicReference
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
        val creatorWindow = AtomicReference<Window?>()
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
                    CommunityModerationDialogs(moderation) { _, modifier ->
                        CaptureCreatorWindow(creatorWindow, modifier)
                    }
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
            pressAndroidBack(creatorWindow)
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithTag(
                    "community-creator-creations"
                ).fetchSemanticsNodes().isEmpty()
            }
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

    @Composable
    private fun CaptureCreatorWindow(window: AtomicReference<Window?>, modifier: Modifier) {
        val owner = generateSequence(LocalView.current.parent) { it.parent }
            .filterIsInstance<DialogWindowProvider>().firstOrNull()
        SideEffect { window.set(owner?.window) }
        Text("Cursor preview", modifier)
    }

    private fun pressAndroidBack(creatorWindow: AtomicReference<Window?>) {
        // Read focus from the actual Compose Dialog window, not merged accessibility text.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        compose.waitUntil(timeoutMillis = 5_000) {
            var hasFocus = false
            instrumentation.runOnMainSync {
                hasFocus = creatorWindow.get()?.decorView?.hasWindowFocus() == true
            }
            hasFocus
        }
        injectBackKey()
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
