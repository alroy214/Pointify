package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ExpertFlamePanelTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun flamePreviewCannotUseLegacyCommunityActionButCanSwitchBackToPulse() {
        var submitted = 0
        val draft = flameDraft(ExpertFlameMotion { rgba, _, _ -> testFrames(rgba) })
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalExpertGifActions provides ExpertGifActions(null),
                    LocalExpertRecipeQueue provides ExpertRecipeQueueAction { _, _ ->
                        ++submitted
                    }
                ) {
                    ExpertGifPanel(draft)
                }
            }
        }
        compose.onNodeWithTag("designer-gif-generate-flame").performClick()
        waitForTag("designer-gif-flame-local")
        compose.onNodeWithTag("expert-community-gif").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, submitted) }
        compose.onNodeWithTag("designer-gif-choose-motion").performClick()
        compose.onNodeWithTag("designer-gif-generate").performClick()
        waitForTag("expert-community-gif")
        compose.onNodeWithTag("expert-community-gif").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, submitted) }
    }

    @Test
    fun unavailableFlameKeepsOriginalAndDoesNotOpenPulseOrPublishing() {
        val draft = flameDraft(ExpertFlameMotion { _, _, _ -> null })
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalExpertGifActions provides ExpertGifActions(null)) {
                    ExpertGifPanel(draft)
                }
            }
        }
        compose.onNodeWithTag("designer-gif-generate-flame").performClick()
        waitForTag("designer-gif-flame-unavailable")
        compose.onNodeWithTag("designer-gif-preview").assertDoesNotExist()
        compose.onNodeWithTag("expert-community-gif").assertDoesNotExist()
        compose.onNodeWithTag("designer-gif-generate").assertIsDisplayed()
    }

    private fun waitForTag(tag: String) = compose.waitUntil(5_000) {
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun flameDraft(motion: ExpertFlameMotion): ExpertRasterDraft {
        val bitmap = Bitmap.createBitmap(18, 18, Bitmap.Config.ARGB_8888)
        for (y in 7..13) for (x in 5..12) bitmap.setPixel(x, y, Color.RED)
        bitmap.setPixel(9, 6, Color.YELLOW)
        val png = try {
            ByteArrayOutputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
        val tokens = LongArray(24).apply {
            this[0] = 3
            this[12] = 2
        }
        return requireNotNull(
            ExpertRasterDraft.fromRender(
                ExpertRecipeRender(SpriteRecipeV2.capture(13, tokens), png, motion)
            )
        )
    }

    private fun testFrames(rgba: ByteArray): ByteArray {
        val delays = byteArrayOf(11, 8, 10, 12, 8, 10)
        val anchor = (6 * 18 + 9) * 4
        val frames = ByteArray(delays.size + delays.size * rgba.size)
        delays.copyInto(frames)
        for (i in delays.indices) {
            val offset = delays.size + i * rgba.size
            rgba.copyInto(frames, offset)
            if (i > 0) {
                frames.fill(0, offset + anchor, offset + anchor + 4)
                val moving = offset + anchor + 4 * (i % 2 + 1)
                rgba.copyInto(frames, moving, anchor, anchor + 4)
            }
        }
        return frames
    }
}
