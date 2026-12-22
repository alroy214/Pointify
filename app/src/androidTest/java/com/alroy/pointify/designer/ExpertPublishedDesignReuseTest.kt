package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertPublishedDesignReuseTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun usePublishedExpertAdoptsItsCommittedProfileWithoutPreparingAnotherLocalDesign() {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        val design = PointerDesign(imageId = "existing-image")
        val committed = SavedPointer("published-expert", "Dragon", design)
        var adopted: SavedPointer? = null
        val newDrafts = AtomicInteger()
        val session = ExpertRasterSession { png(Color.RED) }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalExpertDraftPublication provides {
                        ExpertDraftPublicationUi(
                            R.string.editor_share_to_community,
                            profile = committed,
                            published = true
                        )
                    },
                    LocalAdoptSavedExpertDesign provides {
                        adopted = it
                        true
                    }
                ) {
                    ExpertDesignerContent(
                        session,
                        images,
                        true,
                        { newDrafts.incrementAndGet() },
                        {},
                        null
                    )
                }
            }
        }
        compose.onNodeWithTag("designer-expert-prompt").performTextInput("Dragon")
        compose.runOnIdle {
            val window = compose.activity.window
            WindowCompat.getInsetsController(window, window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
        }
        compose.waitForIdle()
        compose.onNodeWithTag("designer-generate").performClick()
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("designer-use").fetchSemanticsNode() }.isSuccess
        }
        compose.onNodeWithTag("designer-use").performClick()
        compose.runOnIdle {
            assertEquals(committed, adopted)
            assertEquals(0, newDrafts.get())
        }
    }

    private fun png(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.TRANSPARENT)
            val artwork = IntArray(16 * 16) { color }
            bitmap.setPixels(artwork, 0, 16, 8, 8, 16, 16)
            ByteArrayOutputStream().use { bytes ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                bytes.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
