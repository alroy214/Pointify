package com.alroy.pointify

import android.graphics.drawable.Animatable
import android.util.Base64
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityMotion
import com.alroy.pointify.community.CommunityScreenHost
import com.alroy.pointify.community.CommunitySocialRepository
import com.alroy.pointify.community.CommunityViewModel
import com.alroy.pointify.community.CreatorProfile
import com.alroy.pointify.community.DesignSocialState
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.InMemoryGalleryRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PreviewCommunityMotionTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun selectedPreviewStopsBeforeTheReplacementStarts() {
        val first = TestPlayback()
        val second = TestPlayback()
        setRecipeMotion(first, enabled = true)
        assertTrue(first.isRunning)
        setRecipeMotion(first, enabled = false)
        assertFalse(first.isRunning)
        setRecipeMotion(second, enabled = true)
        assertTrue(second.isRunning && !first.isRunning)
        setRecipeMotion(second, enabled = false)
        assertFalse(second.isRunning)
    }

    private class TestPlayback : Animatable {
        private var running = false

        override fun start() {
            running = true
        }

        override fun stop() {
            running = false
        }

        override fun isRunning(): Boolean = running
    }

    @Test
    fun rtlKeepsTwoExclusiveSectionsAndLegacyAnimatedPublicationFallsBackToShapes() {
        val pending = mutableStateOf<CommunityMotion?>(null)
        val shape =
            GalleryDesign(
                "shape-id",
                "creator",
                "",
                "Shape fixture",
                "",
                CommunityCategory.CLASSIC,
                0
            )
        val imported = shape.copy(id = "import-id", title = "Imported fixture", hasImage = true)
        val source = InMemoryGalleryRepository(listOf(shape, imported))
        val gallery = CommunityViewModel(source, FixtureSocial)
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        CommunityScreenHost(
                            controller = gallery,
                            onChooseSource = {},
                            onPublish = {},
                            onReportDesign = {},
                            preview = { _, _ -> },
                            motionCatalog = { mode -> Text(mode.name + " media source") },
                            publicationMotion = pending.value
                        )
                    }
                }
            }
            val shapes = compose.onNodeWithTag("community-motion-SHAPES")
            val images = compose.onNodeWithTag("community-motion-IMAGES")
            val animated = compose.onNodeWithTag("community-motion-ANIMATED")
            shapes.assertIsSelected()
            animated.assertDoesNotExist()
            assertBalancedRtlSegments(shapes, images)
            compose.onNodeWithText(shape.title).assertIsDisplayed()
            compose.onNodeWithText(imported.title).assertDoesNotExist()
            compose.onNodeWithText("IMAGES media source").assertDoesNotExist()

            images.performClick()
            images.assertIsSelected()
            compose.onNodeWithText("IMAGES media source").assertIsDisplayed()
            compose.onNodeWithText(shape.title).assertDoesNotExist()
            compose.onNodeWithText("ANIMATED media source").assertDoesNotExist()

            compose.runOnIdle { pending.value = CommunityMotion.ANIMATED }
            shapes.assertIsSelected()
            animated.assertDoesNotExist()
            compose.onNodeWithText("ANIMATED media source").assertDoesNotExist()
            compose.onNodeWithText("IMAGES media source").assertDoesNotExist()
            compose.onNodeWithText(shape.title).assertIsDisplayed()

            compose.runOnIdle { pending.value = CommunityMotion.IMAGES }
            images.assertIsSelected()
            compose.onNodeWithText("IMAGES media source").assertIsDisplayed()
        } finally {
            compose.runOnIdle { gallery.close() }
        }
    }

    @Test
    fun onlyTrustedTypesFitMediaGroupsAndGifPreviewRequiresChangingPixels() {
        assertFalse(CommunityMotion.SHAPES.acceptsTrustedArt("image/png"))
        assertTrue(CommunityMotion.IMAGES.acceptsTrustedArt("image/png"))
        assertFalse(CommunityMotion.IMAGES.acceptsTrustedArt("image/gif"))
        assertTrue(CommunityMotion.ANIMATED.acceptsTrustedArt("image/gif"))
        assertFalse(CommunityMotion.ANIMATED.acceptsTrustedArt("image/png"))
        assertFalse(CommunityMotion.ANIMATED.acceptsTrustedArt("file.gif"))

        val still = Base64.decode(SINGLE, Base64.DEFAULT)
        val repeats = still.dropLast(1) + still.drop(FRAME_OFFSET).dropLast(1) + still.last()
        assertFalse(hasActualExpertMotion(still))
        assertFalse(hasActualExpertMotion(repeats.toByteArray()))
        assertFalse(hasActualExpertMotion(byteArrayOf(1, 2, 3)))
        assertTrue(hasActualExpertMotion(Base64.decode(MOVING, Base64.DEFAULT)))
    }

    private fun assertBalancedRtlSegments(
        shapes: SemanticsNodeInteraction,
        images: SemanticsNodeInteraction
    ) {
        val shapeBounds = shapes.fetchSemanticsNode().boundsInRoot
        val imageBounds = images.fetchSemanticsNode().boundsInRoot
        assertTrue(shapeBounds.center.x > imageBounds.center.x)
        assertTrue(kotlin.math.abs(shapeBounds.width - imageBounds.width) <= 1f)
    }

    private object FixtureSocial : CommunitySocialRepository {
        override suspend fun loadSocial(designId: String) =
            DesignSocialState(designId, "creator", null, 0, false)

        override suspend fun setStar(designId: String, starred: Boolean) = error("Unused")
        override suspend fun saveComment(designId: String, text: String) = error("Unused")
        override suspend fun deleteOwnComment(designId: String) = error("Unused")
        override suspend fun loadCreator(creatorId: String): CreatorProfile? = null
        override suspend fun setCreatorIgnored(creatorId: String, ignored: Boolean) = Unit
    }

    companion object {
        private const val FRAME_OFFSET = 44
        private const val SINGLE =
            "R0lGODlhEgASAIEAAAAAAP8AAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQJDwAAACwA" +
                "AAAAEgASAEAIIQABCBxIsKDBggEOKlzIsKHDhxAjSpxIsaLFixgzaqQYEAA7"
        private const val MOVING =
            "R0lGODlhEgASAIEAAAAAAP8AAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQJDwAAACwA" +
                "AAAAEgASAAAIIQABCBxIsKDBgwgTKlzIsKHDhxAhBohIsaLFixgzajwYEAAh+QQJDwAAACwK" +
                "AAgAAQABAIEAAAD/AAAAAAAAAAAIBAADBAQAOw=="
    }
}
