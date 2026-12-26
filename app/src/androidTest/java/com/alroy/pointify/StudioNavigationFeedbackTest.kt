package com.alroy.pointify

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.material3.Text
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioNavigationFeedbackTest {
    @get:Rule val compose = createComposeRule()

    @Test fun staticTintPrioritizesPressAndRetainsFocusAndHover() {
        assertEquals(0f, navigationFeedbackAlpha(false, false, false), 0f)
        assertEquals(.04f, navigationFeedbackAlpha(false, true, false), 0f)
        assertEquals(.08f, navigationFeedbackAlpha(false, true, true), 0f)
        assertEquals(.10f, navigationFeedbackAlpha(true, true, true), 0f)
    }

    @Test fun pressAndCancelUseLocalTintWithoutATransition() {
        val interaction = MutableInteractionSource()
        compose.setContent { Text(navigationFeedback(interaction).toString()) }
        compose.onNodeWithText("0.0").assertIsDisplayed()
        val press = PressInteraction.Press(Offset(10f, 20f))
        compose.runOnIdle { assertTrue(interaction.tryEmit(press)) }
        compose.onNodeWithText("0.1").assertIsDisplayed()
        compose.runOnIdle { assertTrue(interaction.tryEmit(PressInteraction.Cancel(press))) }
        compose.onNodeWithText("0.0").assertIsDisplayed()
    }
}
