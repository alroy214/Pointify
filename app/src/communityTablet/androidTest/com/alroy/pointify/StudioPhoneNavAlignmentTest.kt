package com.alroy.pointify

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StudioPhoneNavAlignmentTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun hebrewAccountLabelIsOneWordAndAlignsWithSettings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration)
        config.setLocale(Locale.forLanguageTag("he"))
        val hebrew = context.createConfigurationContext(config)
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides hebrew,
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                MaterialTheme {
                    Box(Modifier.size(width = 360.dp, height = 120.dp)) {
                        StudioBottomBar(
                            progress = 0f,
                            activeSection = Screen.Home,
                            select = {},
                            expand = {},
                            accountAvatar = { Box(Modifier.size(26.dp)) }
                        )
                    }
                }
            }
        }

        val account = compose.onNodeWithText("חשבון", useUnmergedTree = true).assertIsDisplayed()
        val settings = compose.onNodeWithText("הגדרות", useUnmergedTree = true).assertIsDisplayed()
        val accountTop = account.fetchSemanticsNode().boundsInRoot.top
        val settingsTop = settings.fetchSemanticsNode().boundsInRoot.top
        assertEquals(settingsTop, accountTop, 1f)
    }
}
