package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLanguageRowTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun currentLanguageIsVisibleAndTheWholeRtlRowOpensThePicker() {
        var opens = 0
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    AppLanguagePickerEntry("עברית") { opens++ }
                }
            }
        }
        compose.onNodeWithText("עברית", useUnmergedTree = true).assertIsDisplayed()
        val row = compose.onNodeWithTag("app-language-picker")
        row.assertHeightIsAtLeast(64.dp)
        assertEquals(Role.Button, row.fetchSemanticsNode().config[SemanticsProperties.Role])
        row.performClick()
        compose.runOnIdle { assertEquals(1, opens) }
    }
}
