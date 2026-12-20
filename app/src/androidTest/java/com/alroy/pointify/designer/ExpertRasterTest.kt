package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertRasterTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun useInExpertEditorIsExplicitAndSavesOnlyAfterConfirmation() {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        var selected: PointerDesign? = null
        val provider = ExpertRasterSession { png(Color.TRANSPARENT) }
        compose.setContent {
            MaterialTheme {
                ExpertDesignerContent(provider, images, true, { selected = it }, {}, null)
            }
        }
        compose.onNodeWithTag("designer-expert-prompt").performTextInput("Dragon")
        compose.onNodeWithTag("designer-generate").performClick()
        compose.waitUntil(10_000) {
            runCatching {
                compose.onNodeWithTag("designer-use").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }
        compose.runOnIdle { assertNull(selected) }
        compose.onNodeWithTag("designer-use").performClick()
        compose.runOnIdle {
            val id = requireNotNull(selected?.imageId)
            try {
                assertNotNull(images.get(id)?.also { it.recycle() })
            } finally {
                images.remove(id)
            }
        }
    }

    @Test
    fun nanoWordingNeedsExplicitAcceptanceBeforeRendering() {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = "דרקון כחול"
        val rendered = java.util.concurrent.CopyOnWriteArrayList<String>()
        val suggestions = java.util.concurrent.atomic.AtomicInteger()
        val provider = ExpertRasterSession { description ->
            rendered += description
            if (description == original) throw UnsupportedExpertPrompt()
            png(Color.TRANSPARENT)
        }
        val nano = DesignerSession(object : DesignerProvider {
            override suspend fun availability() = DesignerAvailability.READY
            override suspend fun download(onProgress: (Long) -> Unit) = error("Must not download")
            override suspend fun generate(prompt: String): String {
                suggestions.incrementAndGet()
                return "blue dragon"
            }
            override fun close() = Unit
        })
        try {
            runBlocking { nano.check() }
            compose.setContent {
                MaterialTheme {
                    ExpertDesignerContent(provider, images, true, {
                    }, {}, null, nano, captionFirst = true)
                }
            }
            // This workflow tests accepting a caption, not platform keyboard integration.
            val prompt = compose.onNodeWithTag("designer-expert-prompt")
            prompt.assertIsNotFocused().performSemanticsAction(SemanticsActions.SetText) {
                assertTrue(it(AnnotatedString(original)))
            }
            prompt.assertIsNotFocused().assertTextContains(original)
            val generate = compose.onNodeWithTag("designer-generate")
            generate.assertIsDisplayed().assertIsEnabled().performClick()
            waitForTag("designer-expert-accept-caption")
            assertEquals(1, suggestions.get())
            assertTrue(rendered.isEmpty())
            compose.onNodeWithTag("designer-expert-accept-caption").performScrollTo().performClick()
            assertTrue(rendered.isEmpty())
            prompt.assertTextContains("blue dragon")
            generate.assertIsDisplayed().assertIsEnabled().performClick()
            waitForTag("designer-use")
            assertEquals(listOf("blue dragon"), rendered.toList())
            assertEquals(1, suggestions.get())
        } finally {
            nano.close()
        }
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun transparentPreviewUsesExistingLocalImagePathOnlyOnAcceptance() = runBlocking {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        val preview =
            requireNotNull(ExpertRasterSession { png(Color.TRANSPARENT) }.generate("Dragon"))
        val initial = PointerDesign(sizeDp = 42f)
        assertNull(initial.imageId)
        val design = preview.use(images, initial, .5f, .25f)
        val id = requireNotNull(design.imageId)
        try {
            assertEquals(42f, design.sizeDp, 0f)
            assertEquals(.25f, design.hotspotY, 0f)
            assertNotNull(images.get(id)?.also { it.recycle() })
            assertNull(initial.imageId)
        } finally {
            images.remove(id)
        }
    }

    @Test
    fun opaqueAndInvalidOutputCannotBecomeCursor() = runBlocking {
        assertNull(ExpertRasterSession { png(Color.WHITE) }.generate("Dragon"))
        assertNull(ExpertRasterSession { byteArrayOf(1, 2, 3) }.generate("Dragon"))
    }

    @Test
    fun missingRuntimeDoesNotOfferGeneration() = runBlocking {
        val session = ExpertRasterSession(null)
        assertFalse(session.available)
        assertNull(session.generate("Dragon"))
    }

    private fun png(background: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(background)
            val red = IntArray(16 * 16) { Color.RED }
            bitmap.setPixels(red, 0, 16, 8, 8, 16, 16)
            return ByteArrayOutputStream().use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                stream.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
