package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioRtlTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun navigationOrderMirrorsInRtl() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    StudioBottomBar(0f, Screen.Home, {}, {})
                }
            }
        }
        val home = compose.onNodeWithTag("nav-Home").fetchSemanticsNode().boundsInRoot
        val settings = compose.onNodeWithTag("nav-Settings").fetchSemanticsNode().boundsInRoot
        assertTrue("Home must appear on the right in RTL", home.center.x > settings.center.x)
    }
}
