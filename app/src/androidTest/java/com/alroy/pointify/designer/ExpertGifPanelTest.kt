package com.alroy.pointify.designer

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import com.alroy.pointify.core.PointerDesign
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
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
    val compose = createComposeRule()

    @Test
    fun previewNeverAppliesAndRejectedTrialPreservesStillDesign() {
        val images = LocalImages(InstrumentationRegistry.getInstrumentation().targetContext)
        var still: PointerDesign? = null
        val attempts = mutableListOf<ExpertGifPreview>()
        val fixture = mount(
            images,
            18,
            { still = it },
            ExpertGifActions { animation ->
                attempts += animation
                false
            }
        )
        makeStillAndAnimate(fixture)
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
        val fixture = mount(
            images,
            3,
            { still = it },
            ExpertGifActions {
                calls++
                true
            }
        )
        makeStillAndAnimate(fixture)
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
        val fixture = mount(
            images,
            18,
            {
                error("The animation trial must not commit a design")
            },
            ExpertGifActions {
                calls++
                true
            },
            controlled = false // Keep the normal IO implementation independently covered.
        )
        makeStillAndAnimate(fixture)
        waitForTag("designer-gif-preview")
        compose.runOnIdle { assertEquals(0, calls) }
        compose.onNodeWithTag("designer-gif-try").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, calls) }
    }

    private fun mount(
        images: LocalImages,
        blockSide: Int,
        edit: (PointerDesign) -> Unit,
        actions: ExpertGifActions,
        controlled: Boolean = true
    ): StillFixture {
        // Precompute bytes. The actual session, mutex, timeout, decoder and
        // transparency validation still run on every test. Only two synthetic
        // fixtures have their single tiny raster dispatch controlled by the harness.
        val preparedPng = png(blockSide)
        val dispatcher = if (controlled) FixtureDispatcher() else null
        val fixture = StillFixture(dispatcher)
        val backend = ExpertRasterBackend { prompt ->
            fixture.calls.incrementAndGet()
            fixture.prompt.set(prompt)
            preparedPng.copyOf().also { fixture.completed.set(true) }
        }
        val provider = if (dispatcher == null) {
            ExpertRasterSession(backend)
        } else {
            ExpertRasterSession(backend, dispatcher)
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalExpertGifActions provides actions) {
                    ExpertDesignerContent(provider, images, true, edit, {}, null)
                }
            }
        }
        return fixture
    }

    private class StillFixture(val dispatcher: FixtureDispatcher?) {
        val calls = AtomicInteger(0)
        val prompt = AtomicReference<String?>(null)
        val completed = AtomicBoolean(false)

        fun witness(): String =
            "calls=${calls.get()}, prompt=${prompt.get()}, completed=${completed.get()}"
    }

    private class FixtureDispatcher : CoroutineDispatcher() {
        private val queue = LinkedBlockingQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.add(block)
        }

        fun runNext(deadline: Long, witness: () -> String) {
            // Execute only the fixture's existing queued coroutine, outside
            // runOnIdle and never on Android's main/UI thread.
            check(Looper.myLooper() != Looper.getMainLooper())
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw AssertionError("still dispatch deadline: ${witness()}")
            val work = queue.poll(remaining, TimeUnit.NANOSECONDS)
                ?: throw AssertionError("still generation was not dispatched: ${witness()}")
            work.run()
        }
    }

    private fun makeStillAndAnimate(fixture: StillFixture) {
        val prompt = "One sprite"
        compose.onNodeWithTag("designer-expert-prompt").performTextInput(prompt)
        compose.onNodeWithTag("designer-expert-prompt").assertTextContains(prompt, substring = true)
        val generate = compose.onNodeWithTag("designer-generate").assertIsEnabled()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(10_000)
        generate.performClick()
        val failedText =
            InstrumentationRegistry.getInstrumentation()
                .targetContext
                .getString(R.string.designer_failed)
        fun ready(): Int =
            compose.onAllNodesWithTag("designer-gif-generate").fetchSemanticsNodes().size
        fun unsupported(): Int =
            compose.onAllNodesWithTag("designer-expert-unsupported").fetchSemanticsNodes().size
        fun failed(): Int = compose.onAllNodesWithText(failedText).fetchSemanticsNodes().size
        fixture.dispatcher?.runNext(deadline, fixture::witness)
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) throw AssertionError("still draft deadline: ${fixture.witness()}")
        try {
            compose.waitUntil(TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1)) {
                ready() == 1 || unsupported() > 0 || failed() > 0
            }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("still draft never reached terminal UI: ${fixture.witness()}", e)
        }
        assertEquals("one provider invocation: ${fixture.witness()}", 1, fixture.calls.get())
        assertEquals(prompt, fixture.prompt.get())
        assertTrue("provider completion: ${fixture.witness()}", fixture.completed.get())
        assertEquals("still draft failure text visible: ${fixture.witness()}", 0, failed())
        assertEquals("still draft unsupported: ${fixture.witness()}", 0, unsupported())
        assertEquals("still draft did not mount GIF control: ${fixture.witness()}", 1, ready())
        compose.onNodeWithTag("designer-gif-generate")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(10_000) {
            // Missing semantics is normal before the draft arrives. A collection
            // distinguishes absence from a real Compose/runner exception.
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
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
