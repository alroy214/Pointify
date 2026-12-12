package com.alroy.pointify.designer

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.R
import com.alroy.pointify.core.LocalImages
import java.util.concurrent.atomic.AtomicInteger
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
        val expert = ExpertRasterSession {
            calls.incrementAndGet()
            null
        }
        try {
            runBlocking { basic.check() }
            val images = LocalImages(context)
            compose.setContent {
                MaterialTheme {
                    DesignerLauncher(basic, expert, images, true) {}
                }
            }
            compose.onNodeWithText(context.getString(R.string.designer_action)).performClick()
            compose.onNodeWithTag("designer-prompt").performTextInput("Blue dragon")
            compose.onNodeWithTag("designer-expert-toggle")
                .performScrollTo().assertIsOff().performClick()
            compose.onNodeWithTag("designer-expert-prompt").assertTextContains("Blue dragon")
            compose.onNodeWithTag("designer-expert-toggle").assertIsOn()
            compose.onNodeWithTag("designer-expert-prompt").performTextReplacement("Green dragon")
            compose.onNodeWithTag("designer-expert-toggle").performScrollTo().performClick()
            compose.onNodeWithTag("designer-prompt").assertTextContains("Green dragon")
            compose.runOnIdle { assertEquals(0, calls.get()) }
        } finally {
            basic.close()
        }
    }
}
