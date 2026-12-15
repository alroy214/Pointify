package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

class HomePointerFeedbackTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun errorUpdatesStayInOnePoliteLiveRegionAndClearWithRecovery() {
        val problem = mutableStateOf<StudioPointerMessage?>(null)
        compose.setContent {
            MaterialTheme {
                HomePointerHeading(problem.value)
            }
        }

        val feedback = compose.onNodeWithTag("home-pointer-feedback")
        val polite = SemanticsMatcher.expectValue(
            SemanticsProperties.LiveRegion,
            LiveRegionMode.Polite
        )
        feedback.assert(polite)
        compose.runOnIdle { problem.value = StudioPointerMessage("Pointer unavailable", false) }
        feedback.assert(polite).assertTextContains("Pointer unavailable")
        compose.onNodeWithTag("studio-pointer-availability", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("studio-pointer-error", useUnmergedTree = true).assertDoesNotExist()

        compose.runOnIdle {
            problem.value =
                StudioPointerMessage("Pointer could not be applied", true)
        }
        feedback.assert(polite).assertTextContains("Pointer could not be applied")
        compose.onNodeWithTag("studio-pointer-error", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(
            "studio-pointer-availability",
            useUnmergedTree = true
        ).assertDoesNotExist()

        compose.runOnIdle { problem.value = null }
        feedback.assert(polite)
        compose.onNodeWithText("Pointer could not be applied").assertDoesNotExist()
    }
}
