package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertGifPanelTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val pngStage = AtomicInteger()

    @Test
    fun previewNeverAppliesAndRejectedTrialPreservesStillDesign() {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        var still: PointerDesign? = null
        val attempts = mutableListOf<ExpertGifPreview>()
        mount(
            images,
            18,
            { still = it },
            ExpertGifActions { animation ->
                attempts += animation
                false
            }
        )
        makeStillAndAnimate()
        waitForTag("designer-gif-preview")
        compose.runOnIdle {
            assertTrue(attempts.isEmpty())
            assertNull(still)
        }

        compose.onNodeWithTag("designer-gif-try").performScrollTo().performClick()
        waitForTag("designer-gif-trial-failed")
        compose.runOnIdle {
            val animation = attempts.single()
            assertTrue(animation.clip.frames.size > 1)
            val hotspot = animation.withHotspot(PointerDesign(sizeDp = 42f))
            assertEquals(42f, hotspot.sizeDp, 0f)
            assertTrue(hotspot.hotspotX in 0.49f..0.55f)
            assertTrue(hotspot.hotspotY in 0.49f..0.55f)
            assertNull(still)
        }

        compose.onNodeWithTag("designer-use").performClick()
        compose.runOnIdle {
            val id = requireNotNull(still?.imageId)
            try {
                assertNotNull(images.get(id)?.also { it.recycle() })
                assertEquals(1, attempts.size)
            } finally {
                images.remove(id)
            }
        }
    }

    @Test
    fun tinyValidStaticCutoutThatCannotAnimateHasNoNativeTrial() {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        var calls = 0
        var still: PointerDesign? = null
        mount(
            images,
            3,
            { still = it },
            ExpertGifActions {
                calls++
                true
            }
        )
        makeStillAndAnimate()
        waitForTag("designer-gif-preview-failed")
        compose.onNodeWithTag("designer-gif-try").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(0, calls)
            assertNull(still)
        }
    }

    @Test
    fun supportedPreviewOnlyCallsInjectedTrialOnExplicitTry() {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        var calls = 0
        mount(
            images,
            18,
            {
                error("The animation trial must not commit a design")
            },
            ExpertGifActions {
                calls++
                true
            }
        )
        makeStillAndAnimate()
        waitForTag("designer-gif-preview")
        compose.runOnIdle { assertEquals(0, calls) }
        compose.onNodeWithTag("designer-gif-try").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, calls) }
    }

    private fun mount(
        images: LocalImages,
        blockSide: Int,
        edit: (PointerDesign) -> Unit,
        actions: ExpertGifActions
    ) {
        val provider = ExpertRasterSession {
            pngStage.set(1)
            png(blockSide).also { pngStage.set(2) }
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalExpertGifActions provides actions) {
                    ExpertDesignerContent(provider, images, true, edit, {}, null)
                }
            }
        }
    }

    private fun makeStillAndAnimate() {
        compose.onNodeWithTag("designer-expert-prompt").performTextInput("One sprite")
        compose.runOnIdle {
            val window = compose.activity.window
            WindowCompat.getInsetsController(
                window,
                window.decorView
            ).hide(WindowInsetsCompat.Type.ime())
        }
        compose.waitForIdle()
        compose.onNodeWithTag("designer-generate")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        try {
            waitForTag("designer-gif-generate")
        } catch (error: ComposeTimeoutException) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val previewCount = runCatching {
                val description = context.getString(R.string.designer_candidate)
                compose.onAllNodesWithContentDescription(description, useUnmergedTree = true)
                    .fetchSemanticsNodes().size
            }.getOrDefault(-1)
            val failureCount = runCatching {
                val failureMessage = context.getString(R.string.designer_failed)
                compose.onAllNodesWithText(failureMessage, useUnmergedTree = true)
                    .fetchSemanticsNodes().size
            }.getOrDefault(-1)
            val gifCount = runCatching {
                compose.onAllNodesWithTag("designer-gif-generate", useUnmergedTree = true)
                    .fetchSemanticsNodes().size
            }.getOrDefault(-1)
            val stage = listOf("not_started", "fixture_started", "fixture_returned")[pngStage.get()]
            throw AssertionError(
                "Expert still state: $stage; previews=$previewCount; errors=$failureCount; gifButtons=$gifCount",
                error
            )
        }
        compose.onNodeWithTag("designer-gif-generate").performScrollTo().performClick()
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) {
            runCatching {
                compose.onNodeWithTag(tag).fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }
    }

    private fun png(blockSide: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            val origin = 16 - blockSide / 2
            val pixels = IntArray(blockSide * blockSide) { Color.RED }
            bitmap.setPixels(pixels, 0, blockSide, origin, origin, blockSide, blockSide)
            return ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
