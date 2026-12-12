package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DisplayScalingGuidanceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun describesSupportedToggleAndHidesUnavailableSettingsShortcut() {
        val supported = mutableStateOf(true)
        val enabled = mutableStateOf(false)
        var opened = 0
        compose.setContent {
            MaterialTheme {
                Column { DisplayScalingGuidance(supported.value, enabled.value) { opened++ } }
            }
        }
        val shortcut = compose.onNodeWithText(text(R.string.display_scaling_settings))
        compose.onNodeWithText(text(R.string.display_scaling_auto_off)).assertExists()
        shortcut.performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            enabled.value = true
        }
        compose.onNodeWithText(text(R.string.adaptive_scaling_experimental_note)).assertExists()
        compose.onNodeWithText(text(R.string.display_scaling_auto_off)).assertDoesNotExist()
        compose.runOnIdle { supported.value = false }
        compose.onNodeWithText(text(R.string.display_profile_global_note)).assertExists()
        shortcut.assertDoesNotExist()
    }

    private fun text(id: Int) =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}
