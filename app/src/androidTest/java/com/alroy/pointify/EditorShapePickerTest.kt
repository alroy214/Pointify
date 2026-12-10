package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.alroy.pointify.core.PointerDesign
import org.junit.Rule
import org.junit.Test

class EditorShapePickerTest {
    @get:Rule val compose = createComposeRule()

    private fun showPicker(compact: Boolean) {
        compose.setContent {
            var design by remember { mutableStateOf(PointerDesign()) }
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    EditorControls(design, { design = it }, compactShapes = compact)
                }
            }
        }
    }

    @Test fun compactShowsOnlyCurrentShapeUntilOpened() {
        showPicker(compact = true)
        compose.onNodeWithTag("editor-shape-Arrow").assertDoesNotExist()
        compose.onNodeWithTag("editor-shape-picker").assertIsDisplayed().performClick()
        compose.onNodeWithTag("editor-shape-Arrow").assertIsSelected()
        compose.onNodeWithTag("editor-shape-Dot").performClick()
        compose.onNodeWithTag("editor-shape-picker").assertTextContains("Dot")
        compose.onNodeWithTag("editor-shape-Dot").assertDoesNotExist()
    }

    @Test fun wideRetainsTheExistingShapeGrid() {
        showPicker(compact = false)
        compose.onNodeWithTag("editor-shape-picker").assertDoesNotExist()
        compose.onNodeWithTag("editor-shape-Arrow").assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("editor-shape-Dot").performClick().assertIsSelected()
    }
}
