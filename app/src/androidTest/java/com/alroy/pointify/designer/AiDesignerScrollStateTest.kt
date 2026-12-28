package com.alroy.pointify.designer

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class AiDesignerScrollStateTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun deferredDesignerAvailabilityCannotClampRestoredScroll() {
        val inEditor = mutableStateOf(true)
        val scroll = ScrollState(0)
        val pending = CompletableDeferred<DesignerAvailability>()
        var gate = CompletableDeferred(DesignerAvailability.READY)
        lateinit var buttonLabel: String
        compose.setContent {
            MaterialTheme {
                val context = LocalContext.current
                buttonLabel = context.getString(R.string.designer_action)
                val images = remember(context) { LocalImages(context) }
                if (inEditor.value) {
                    Column(
                        Modifier.height(160.dp).testTag("editor-test-scroll").verticalScroll(scroll)
                    ) {
                        AiDesignerEntry(images, enabled = true, edit = {
                        }, createProvider = { fake(gate) })
                        Spacer(Modifier.height(500.dp))
                    }
                }
            }
        }
        compose.onNodeWithText(buttonLabel).assertIsEnabled()
        compose.onNodeWithTag(
            "editor-test-scroll"
        ).performSemanticsAction(SemanticsActions.ScrollBy) {
            it(0f, 10_000f)
        }
        val bottom = compose.runOnIdle {
            assertEquals(scroll.maxValue, scroll.value)
            inEditor.value = false
            gate = pending
            scroll.value
        }
        compose.waitForIdle()
        compose.runOnIdle { inEditor.value = true }
        // Hold the asynchronous provider check open until the replacement viewport has measured.
        compose.onNodeWithText(buttonLabel).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(bottom, scroll.maxValue)
            assertEquals(bottom, scroll.value)
        }
        pending.complete(DesignerAvailability.READY)
        compose.waitForIdle()
        compose.onNodeWithText(buttonLabel).assertIsEnabled()
        compose.runOnIdle { assertEquals(bottom, scroll.value) }
    }

    @Test
    fun typingRegenerationAndPauseKeepTheDesignerAndLastResultInPlace() {
        val lifecycleOwner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val regeneration = CompletableDeferred<String>()
        val requests = AtomicInteger()
        lateinit var buttonLabel: String
        compose.runOnUiThread { lifecycleOwner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides lifecycleOwner,
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                MaterialTheme {
                    val context = LocalContext.current
                    buttonLabel = context.getString(R.string.designer_action)
                    AiDesignerEntry(
                        remember(context) { LocalImages(context) },
                        enabled = true,
                        edit = {},
                        createProvider = { regenerationProvider(requests, regeneration) }
                    )
                }
            }
        }
        compose.onNodeWithText(buttonLabel).assertIsEnabled().performClick()
        assertPromptTypingKeepsLayout()
        val prompt = compose.onNodeWithTag("designer-prompt")
        compose.onNodeWithTag("designer-generate").performClick()
        val regenerate = compose.onNodeWithTag("designer-regenerate")
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(hasTestTag("designer-regenerate") and isEnabled())
                .fetchSemanticsNodes().size == 1
        }
        regenerate.assertIsEnabled()
        val beforeRegeneration = designerGeometry()
        regenerate.performClick()
        compose.onNodeWithTag("designer-generating").assertExists()
        regenerate.assertIsNotEnabled()
        assertRegenerationLayout(beforeRegeneration)
        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        compose.runOnIdle { lifecycleOwner.lifecycle.currentState = Lifecycle.State.RESUMED }
        regenerate.assertIsEnabled()
        prompt.assertTextContains("blue arrow")
        compose.onNodeWithTag("designer-use").assertIsEnabled()
        assertEquals(2, requests.get())
    }

    private fun assertPromptTypingKeepsLayout() {
        val prompt = compose.onNodeWithTag("designer-prompt")
        assertFocusedPromptLayout()
        val beforeTyping = designerGeometry()
        val promptBefore = prompt.fetchSemanticsNode().boundsInRoot
        val footer = compose.onNodeWithTag("designer-footer")
        val footerBefore = footer.fetchSemanticsNode().boundsInRoot
        var expected = "blue"
        for (letter in " arrow") {
            prompt.performTextInput(letter.toString())
            expected += letter
            prompt.assertIsFocused().assertTextContains(expected)
            assertEquals(beforeTyping, designerGeometry())
            assertEquals(promptBefore, prompt.fetchSemanticsNode().boundsInRoot)
            assertEquals(footerBefore, footer.fetchSemanticsNode().boundsInRoot)
            val selection =
                prompt.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
            assertEquals(expected.length, selection.start)
            assertEquals(expected.length, selection.end)
        }
    }

    private data class DesignerGeometry(val sheet: Rect, val header: Rect)

    private fun designerGeometry() = DesignerGeometry(
        compose.onNodeWithTag("designer-basic-sheet").fetchSemanticsNode().boundsInRoot,
        compose.onNodeWithTag("designer-banner").fetchSemanticsNode().boundsInRoot
    )

    private fun assertRegenerationLayout(before: DesignerGeometry) {
        val after = designerGeometry()
        assertEquals(before.sheet.width, after.sheet.width, 0.5f)
        assertEquals(before.header.width, after.header.width, 0.5f)
        assertEquals(before.header.height, after.header.height, 0.5f)
        assertEquals(before.sheet.left, after.sheet.left, 0.5f)
        assertEquals(
            before.header.left - before.sheet.left,
            after.header.left - after.sheet.left,
            0.5f
        )
        assertEquals(before.header.top - before.sheet.top, after.header.top - after.sheet.top, 0.5f)
        // Disabling the focused field during generation may dismiss the IME and recenter.
        // A stable viewport must still preserve the original absolute banner position.
        if (before.sheet.height == after.sheet.height) assertEquals(before.header, after.header)
        compose.onNodeWithTag("designer-footer").assertIsDisplayed()
    }

    private fun assertFocusedPromptLayout() {
        val prompt = compose.onNodeWithTag("designer-prompt")
        val banner = compose.onNodeWithTag("designer-banner")
        val sheet = compose.onNodeWithTag("designer-basic-sheet")
        val widthBeforeFocus = sheet.fetchSemanticsNode().boundsInRoot.width
        prompt.performScrollTo().performClick()
        prompt.performTextInput("blue")
        prompt.performScrollTo().assertIsDisplayed()
        val bannerBounds = banner.fetchSemanticsNode().boundsInRoot
        val promptBounds = prompt.fetchSemanticsNode().boundsInRoot
        val footer = compose.onNodeWithTag("designer-footer").assertIsDisplayed()
        assertEquals(widthBeforeFocus, sheet.fetchSemanticsNode().boundsInRoot.width, 0.5f)
        assertTrue(bannerBounds.bottom <= promptBounds.top)
        assertTrue(promptBounds.bottom <= footer.fetchSemanticsNode().boundsInRoot.top)
    }

    private fun regenerationProvider(
        requests: AtomicInteger,
        regeneration: CompletableDeferred<String>
    ) = object : DesignerProvider {
        override fun inspectWords(description: String): List<BasicPromptWord> =
            description.split(" ").filter(String::isNotBlank).map {
                BasicPromptWord(it, BasicPromptStatus.RECOGNIZED)
            }

        override suspend fun availability() = DesignerAvailability.READY
        override suspend fun download(onProgress: (Long) -> Unit) = Unit

        override suspend fun generate(prompt: String): String =
            if (requests.incrementAndGet() == 1) {
                """
                {"shape":"Arrow","fillRgb":"0000FF","outlineRgb":"FFFFFF",
                "sizeDp":24,"strokeDp":1.5,"opacity":0.85}
                """.trimIndent()
            } else {
                regeneration.await()
            }

        override fun close() = Unit
    }

    private fun fake(gate: CompletableDeferred<DesignerAvailability>) = object : DesignerProvider {
        override suspend fun availability() = gate.await()
        override suspend fun download(onProgress: (Long) -> Unit) = Unit
        override suspend fun generate(prompt: String): String? = null
        override fun close() = Unit
    }
}
