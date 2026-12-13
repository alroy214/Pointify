package com.alroy.pointify.designer

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.R
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ExpertLinkedMotionEntryTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun explicitActionReportsUnavailableWithoutReplacingStillOrStartingPlayback() {
        val calls = AtomicInteger()
        val request = LinkedMotionRequest {
            assertEquals("Only the tail swings", it)
            calls.incrementAndGet()
            LinkedMotionResult.Unavailable
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLinkedMotionRequest provides request) {
                    ExpertLinkedMotionEntry("Only the tail swings", enabled = true)
                }
            }
        }
        assertEquals(0, calls.get())
        compose.onNodeWithTag("designer-linked-motion").performClick()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(
            context.getString(R.string.designer_linked_unavailable)
        ).assertExists()
        compose.onNodeWithTag("designer-gif-preview").assertDoesNotExist()
        assertEquals(1, calls.get())
    }
}
