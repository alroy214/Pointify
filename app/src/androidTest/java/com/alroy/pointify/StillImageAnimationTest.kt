package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class StillImageAnimationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun checkboxIsOptionalAndDoesNotCarryToAnotherImage() {
        val image = mutableStateOf("first")
        compose.setContent {
            MaterialTheme {
                StillImageAnimation(image.value) { motion ->
                    Text(image.value, motion.testTag("original-still"))
                }
            }
        }
        val checkbox = compose.onNodeWithTag("still-image-animation")
        checkbox.assertIsOff().performClick().assertIsOn()
        compose.onNodeWithTag("original-still").assertIsDisplayed()
        checkbox.performClick().assertIsOff()
        checkbox.performClick().assertIsOn()
        compose.runOnIdle { image.value = "second" }
        checkbox.assertIsOff()
        compose.onNodeWithTag("original-still").assertIsDisplayed()
    }
}
