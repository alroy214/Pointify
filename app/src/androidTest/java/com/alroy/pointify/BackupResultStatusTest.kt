package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupResultStatusTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun reusesPoliteStatusAndClearsOldFeedback() {
        val result = mutableStateOf<Int?>(null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent { MaterialTheme { BackupResultStatus(result.value) } }
        val status = compose.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        )
        status.assertExists()
        compose.runOnIdle { result.value = R.string.backup_invalid_file }
        compose.onNodeWithText(context.getString(R.string.backup_invalid_file)).assertExists()
        status.assertExists()
        compose.runOnIdle { result.value = null }
        compose.onNodeWithText(context.getString(R.string.backup_invalid_file)).assertDoesNotExist()
        compose.runOnIdle { result.value = R.string.backup_restored }
        compose.onNodeWithText(context.getString(R.string.backup_restored)).assertExists()
        status.assertExists()
    }
}
