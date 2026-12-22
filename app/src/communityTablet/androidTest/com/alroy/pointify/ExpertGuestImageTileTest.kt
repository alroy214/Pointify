package com.alroy.pointify

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ExpertGuestImageTileTest {
    @Test
    fun exactVerifiedArtworkCaptionsMatchGithubWithoutOrderOrInventedCredit() {
        val fire = "cb994b5d502c8f22fda6811898a2e2509ffefd9ed217ccbae39d21d749bed221"
        val unicorn = "f0250309c571b19bd663a568132988a7e74496fdab42f9b1bc797d12bc13f75e"
        val alien = "3925bc4c869c7ee88caa727c2c9e23798b51b2440e68e43d2094da94867bb41a"
        val shuffled = listOf(unicorn, fire, alien)
        val labels = shuffled.map { verifiedExpertPngTitle("image/png", it, true, null) }
        assertEquals(listOf("Unicorn", "Fire", "Neon Alien"), labels)
        assertEquals(
            "Verified title",
            verifiedExpertPngTitle("image/png", fire, true, "Verified title")
        )
        assertEquals(null, verifiedExpertPngTitle("image/png", "0".repeat(64), true, null))
        assertEquals(null, verifiedExpertPngTitle("image/png", fire, false, "Verified title"))
        assertEquals(null, verifiedExpertPngTitle("image/gif", fire, true, null))
    }

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun imageOpensPreviewAndShareRemainsAnIndependentAction() {
        val thumbnail = mutableStateOf<Result<Bitmap>?>(null)
        var opened = 0
        var shared = 0
        var saved = 0
        compose.setContent {
            MaterialTheme {
                ExpertGuestImageTile(
                    "Image 1",
                    thumbnail.value,
                    { opened++ },
                    share = { shared++ },
                    favorite = ExpertImageFavoriteAction(
                        R.string.expert_image_favorite_add,
                        busy = false,
                        needsRemote = true
                    ) { saved++ }
                ) { Text("Fixture star") }
            }
        }
        compose.onNodeWithTag("expert-image-thumbnail-loading").assertIsDisplayed()
        compose.onNodeWithTag("expert-image-share").assertIsNotEnabled()
        compose.runOnIdle {
            thumbnail.value = Result.success(Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        }
        compose.onNodeWithTag("expert-image-thumbnail", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Image 1").assertHasClickAction().performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(0, shared)
        }
        compose.onNodeWithText("Image 1", useUnmergedTree = true).assertIsDisplayed()
        val save = compose.onNodeWithTag("community-card-heart-Image 1")
        val star = compose.onNodeWithText("Fixture star")
        val share = compose.onNodeWithTag("expert-image-share")
        fun centerX(node: androidx.compose.ui.test.SemanticsNodeInteraction): Float =
            node.fetchSemanticsNode().boundsInRoot.center.x
        assertTrue(centerX(save) < centerX(star))
        assertTrue(centerX(star) < centerX(share))
        save.performClick()
        share.performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(1, shared)
            assertEquals(1, saved)
        }
    }
}
