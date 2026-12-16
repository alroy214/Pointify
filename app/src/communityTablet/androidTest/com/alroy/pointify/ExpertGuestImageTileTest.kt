package com.alroy.pointify

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ExpertGuestImageTileTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun imageOpensPreviewAndShareRemainsAnIndependentAction() {
        val thumbnail = mutableStateOf<Result<Bitmap>?>(null)
        var opened = 0
        var shared = 0
        compose.setContent {
            MaterialTheme {
                ExpertGuestImageTile("Image 1", thumbnail.value, { opened++ }, share = { shared++ })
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
        compose.onNodeWithTag("expert-image-share").performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            assertEquals(1, shared)
        }
    }
}
