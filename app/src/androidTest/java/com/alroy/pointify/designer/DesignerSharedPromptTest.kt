package com.alroy.pointify.designer

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DesignerSharedPromptTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun switchingExpertModeKeepsPromptWithoutGenerating() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val calls = AtomicInteger()
        val basic = DesignerSession(object : DesignerProvider {
            override suspend fun availability() = DesignerAvailability.READY
            override suspend fun download(onProgress: (Long) -> Unit) = Unit
            override suspend fun generate(prompt: String): String? {
                calls.incrementAndGet()
                return null
            }

            override fun close() = Unit
        })
        val lexicon = ExpertPromptLexicon(
            listOf("blue", "green", "dragon", "red", "fire", "ice", "leaf", "white", "star")
                .mapIndexed { index, word -> word to index + 3 }.toMap(),
            emptyMap()
        )
        val expert = ExpertRasterSession(object : ExpertRasterBackend {
            override val validatesVocabulary = true

            override fun inspectPrompt(description: String) = lexicon.inspect(description)

            override suspend fun generate(description: String): ByteArray? {
                calls.incrementAndGet()
                return null
            }
        })
        try {
            runBlocking { basic.check() }
            val images = LocalImages(context)
            compose.setContent {
                MaterialTheme {
                    DesignerLauncher(basic, expert, images, true) {}
                }
            }
            compose.onNodeWithText(context.getString(R.string.designer_action)).performClick()
            compose.onNodeWithTag("designer-input-NANO").assertIsSelected()
            compose.onNodeWithTag("designer-prompt").performTextInput("Blue dragon")
            compose.onNodeWithTag("designer-refresh-suggestions").performScrollTo().performClick()
            compose.onNodeWithTag("designer-prompt").assertTextContains("Blue dragon")
            // Exercise the visible checkbox's action without racing a touch against the IME resize.
            compose.onNodeWithTag("designer-expert-toggle")
                .performScrollTo().assertIsDisplayed().assertIsOff()
                .performSemanticsAction(SemanticsActions.OnClick)
            val expertPrompt = awaitPrompt("designer-expert-prompt").performScrollTo()
            expertPrompt.assertTextContains("Blue dragon")
            compose.onNodeWithTag("designer-input-NANO").assertDoesNotExist()
            compose.onNodeWithTag("designer-input-FREE_TEXT").assertDoesNotExist()
            compose.onNodeWithTag("designer-prompt").assertDoesNotExist()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("designer-refresh-suggestions")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            // Invoke the visible refresh action without racing scroll placement against the IME.
            compose.onNodeWithTag("designer-refresh-suggestions")
                .performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.OnClick)
            val labels = context.resources.getStringArray(R.array.expert_inspiration_labels)
            val nextSuggestion = labels[3]
            compose.onNodeWithText(nextSuggestion).assertIsDisplayed()
            expertPrompt.assertTextContains("Blue dragon")
            compose.onNodeWithTag("designer-expert-toggle").assertIsOn()
            expertPrompt.performTextReplacement("Green dragon")
            compose.onNodeWithTag("designer-expert-toggle")
                .performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.OnClick)
            awaitPrompt("designer-prompt").performScrollTo()
                .assertTextContains("Green dragon")
            compose.onNodeWithTag("designer-expert-prompt").assertDoesNotExist()
            compose.runOnIdle { assertEquals(0, calls.get()) }
        } finally {
            basic.close()
        }
    }

    @Test
    fun generatingExpertDoesNotClaimModelIsMissing() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val generation = CompletableDeferred<ByteArray?>()
        val started = AtomicBoolean(false)
        val expert = ExpertRasterSession {
            started.set(true)
            generation.await()
        }
        try {
            val images = LocalImages(context)
            compose.setContent {
                MaterialTheme {
                    ExpertDesignerContent(expert, images, true, {}, {}, {})
                }
            }
            compose.onNodeWithTag("designer-expert-prompt").performTextInput("Red ring")
            compose.onNodeWithTag("designer-generate")
                .performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(5_000) { started.get() }
            compose.onNodeWithTag("designer-expert-toggle").assertIsOn().assertIsNotEnabled()
            val unavailable = context.getString(R.string.designer_expert_description)
            val modeNote = context.getString(R.string.designer_expert_mode_note)
            compose.onNodeWithText(unavailable).assertDoesNotExist()
            compose.onNodeWithText(modeNote).assertExists()
        } finally {
            generation.complete(null)
        }
    }

    @Test
    fun expertInputSurvivesStopWithoutSubmitting() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val calls = AtomicInteger()
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val provider = object : DesignerProvider {
            override suspend fun availability() = DesignerAvailability.READY
            override suspend fun download(onProgress: (Long) -> Unit) = Unit
            override suspend fun generate(prompt: String): String? {
                calls.incrementAndGet()
                return null
            }

            override fun close() = Unit
        }
        val expert = ExpertRasterBackend {
            calls.incrementAndGet()
            null
        }
        val images = LocalImages(context)
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalLifecycleOwner provides owner,
                    LocalExpertRasterBackend provides expert
                ) {
                    AiDesignerEntry(images, true, { calls.incrementAndGet() }) { provider }
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.designer_action)).performClick()
        awaitPrompt("designer-prompt").performTextInput("Blue dragon")
        compose.onNodeWithTag("designer-expert-toggle").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        awaitPrompt("designer-expert-prompt").assertTextContains("Blue dragon")

        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.CREATED }
        compose.onNodeWithTag("designer-expert-prompt").assertIsNotEnabled()
            .assertTextContains("Blue dragon")
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }

        awaitPrompt("designer-expert-prompt").assertTextContains("Blue dragon")
        compose.onNodeWithTag("designer-expert-toggle").performScrollTo().assertIsOn()
        assertEquals(0, calls.get())
    }

    private fun awaitPrompt(tag: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1
        }
        return compose.onNodeWithTag(tag)
    }
}
