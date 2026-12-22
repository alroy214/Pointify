package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.LocalStillImageCursorControls
import com.alroy.pointify.R
import com.alroy.pointify.StillImageCursorControls
import com.alroy.pointify.core.CursorMotionMode
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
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
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun useInExpertEditorIsExplicitAndSavesOnlyAfterConfirmation() {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        var selected: PointerDesign? = null
        val provider = ExpertRasterSession { png(Color.TRANSPARENT) }
        val attempts = AtomicInteger()
        val animation = StillImageCursorControls(
            startCursor = { _, _ ->
                attempts.incrementAndGet()
                true
            },
            stop = {}
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalStillImageCursorControls provides animation) {
                    ExpertDesignerContent(provider, images, true, { selected = it }, {}, null)
                }
            }
        }
        compose.onNodeWithTag("designer-expert-prompt").performTextInput("Dragon")
        clickGenerate()
        compose.waitUntil(10_000) {
            runCatching {
                compose.onNodeWithTag("designer-use").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }
        compose.onNodeWithTag("studio-cursor-motion-slider").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { check(it(1f)) }
        compose.runOnIdle {
            assertNull(selected)
            assertEquals(0, attempts.get())
        }
        compose.onNodeWithTag("designer-use").performClick()
        compose.runOnIdle {
            val design = requireNotNull(selected)
            val id = requireNotNull(design.imageId)
            try {
                assertEquals(CursorMotionMode.WhileMoving, animation.mode(design))
                assertEquals(0, attempts.get())
                assertNotNull(images.get(id)?.also { it.recycle() })
            } finally {
                images.remove(id)
            }
        }
    }

    @Test
    fun expertKeepsPromptReachableAndLabelsDismissSeparatelyFromGeneration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val images = LocalImages(context)
        var dismissals = 0
        val provider = ExpertRasterSession { png(Color.TRANSPARENT) }
        compose.setContent {
            MaterialTheme {
                ExpertDesignerContent(provider, images, true, {
                }, { dismissals++ }, null)
            }
        }

        val prompt = compose.onNodeWithTag("designer-expert-prompt")
        val generate = compose.onNodeWithTag("designer-generate")
        compose.onNodeWithTag("designer-banner").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.designer_title)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.designer_on_device)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.designer_close)).assertDoesNotExist()
        val close = hasTestTag("designer-close") and hasAnyAncestor(hasTestTag("designer-banner"))
        compose.onNode(close).assertIsDisplayed()
        prompt.assertIsDisplayed()
        val actionWidth = generate.fetchSemanticsNode().boundsInRoot.width
        val footerWidth = compose.onNodeWithTag(
            "designer-footer"
        ).fetchSemanticsNode().boundsInRoot.width
        assertTrue(actionWidth > footerWidth * .75f)

        prompt.performTextInput("Dragon")
        clickGenerate()
        waitForTag("designer-expert-preview")
        compose.onNodeWithTag("designer-gif-preview").assertDoesNotExist()
        compose.onNodeWithTag("designer-gif-generate").assertDoesNotExist()
        prompt.assertIsDisplayed()
        compose.onNodeWithTag("designer-use").assertIsDisplayed()
        compose.onNodeWithTag("designer-regenerate").assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.designer_close))
            .assertIsDisplayed()
            .performClick()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun refreshingInspirationDoesNotChangeTypedPrompt() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val typed = "My own pointer"
        val changes = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                Column { DesignerSuggestions(typed, changeDescription = { changes += it }) }
            }
        }
        val first = context.getString(R.string.designer_suggestion_minimal)
        val retro = context.getString(R.string.designer_suggestion_retro)
        val cute = context.getString(R.string.designer_suggestion_cute)
        compose.onNodeWithText(first).assertIsDisplayed()
        compose.onNodeWithText(retro).assertExists()
        compose.onNodeWithText(cute).assertDoesNotExist()
        compose.onNodeWithTag("designer-refresh-suggestions").assertIsDisplayed().performClick()
        compose.onNodeWithText(retro).assertDoesNotExist()
        compose.onNodeWithText(cute).assertIsDisplayed()
        compose.runOnIdle { assertTrue(changes.isEmpty()) }
    }

    @Test
    fun foreignPromptStaysVisibleAndOnlySupportedTokensReachTheImageModel() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val images = LocalImages(context)
        val original = "דרקון כחול"
        val lexicon =
            ExpertPromptLexicon(mapOf("blue" to 3, "dragon" to 4), mapOf(original to "blue dragon"))
        val rendered = java.util.concurrent.CopyOnWriteArrayList<String>()
        val provider = ExpertRasterSession(object : ExpertRasterBackend {
            override val validatesVocabulary: Boolean get() = true

            override fun inspectPrompt(description: String) = lexicon.inspect(description)

            override suspend fun generate(description: String): ByteArray {
                rendered += description
                return png(Color.TRANSPARENT)
            }
        })
        compose.setContent {
            MaterialTheme { ExpertDesignerContent(provider, images, true, {}, {}, null) }
        }
        val field = compose.onNodeWithTag("designer-expert-prompt")
        field.performTextInput("$original blorp")
        val unknown = context.getString(R.string.expert_vocabulary_unknown, "blorp")
        compose.waitUntil(10_000) {
            runCatching {
                compose.onNodeWithContentDescription(unknown).fetchSemanticsNode()
            }.isSuccess
        }
        compose.onNodeWithTag("designer-generate").assertIsNotEnabled()
        assertTrue(rendered.isEmpty())
        field.performTextReplacement(original)
        compose.waitUntil(10_000) {
            runCatching { compose.onNodeWithTag("designer-generate").assertIsEnabled() }.isSuccess
        }
        clickGenerate()
        waitForTag("designer-use")
        compose.onNodeWithTag("designer-expert-prompt").assertTextContains(original)
        assertEquals(listOf("blue dragon"), rendered.toList())
    }

    private fun clickGenerate() {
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

    @Test
    fun timedOutGenerationReturnsFailureAndAllowsRetry() = runBlocking {
        val calls = AtomicInteger()
        val session = ExpertRasterSession(1_000L) {
            if (calls.incrementAndGet() == 1) awaitCancellation()
            null
        }
        assertNull(session.generate("Dragon"))
        assertNull(session.generate("Dragon"))
        assertEquals(2, calls.get())
    }

    @Test
    fun invalidPngNeverBecomesDraftAndNextValidPngWorks() = runBlocking {
        val outputs = listOf(byteArrayOf(1, 2, 3), png(Color.TRANSPARENT)).iterator()
        val session = ExpertRasterSession { outputs.next() }
        assertNull(session.generate("Dragon"))
        assertNotNull(session.generate("Dragon"))
    }

    @Test
    fun activeGenerationIsExclusiveAndParentCancellationReleasesIt() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val session = ExpertRasterSession {
            if (calls.incrementAndGet() == 1) {
                started.complete(Unit)
                awaitCancellation()
            }
            png(Color.TRANSPARENT)
        }
        val first = launch {
            session.generate("First dragon")
            error("Parent cancellation must not become a normal generation result")
        }
        started.await()
        assertNull(session.generate("Concurrent dragon"))
        assertEquals(1, calls.get())
        first.cancelAndJoin()
        assertNotNull(session.generate("Retry dragon"))
        assertEquals(2, calls.get())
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
