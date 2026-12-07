package com.alroy.pointify

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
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
        val indicator = compose.onNodeWithTag(
            "navigation-indicator"
        ).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Indicator must mirror with Home",
            kotlin.math.abs(indicator.center.x - home.center.x) < home.width / 2f
        )
    }

    @Test
    fun physicalHorizontalSliderKeepsLeftToRightCoordinatesInRtl() {
        val physical = mutableFloatStateOf(50f)
        val logical = mutableFloatStateOf(50f)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    Column {
                        ValueSlider(
                            "Physical axis",
                            physical.floatValue,
                            0f..100f,
                            SliderValueFormat.Percent,
                            physicalCoordinates = true
                        ) {
                            physical.floatValue =
                                it
                        }
                        ValueSlider(
                            "Logical axis",
                            logical.floatValue,
                            0f..100f,
                            SliderValueFormat.Percent
                        ) { logical.floatValue = it }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Physical axis").performTouchInput {
            click(Offset(width * 0.2f, height / 2f))
        }
        compose.onNodeWithContentDescription("Logical axis").performTouchInput {
            click(Offset(width * 0.2f, height / 2f))
        }
        compose.runOnIdle {
            assertTrue("Physical X must increase from left to right", physical.floatValue < 35f)
            assertTrue(
                "Ordinary RTL sliders must increase from right to left",
                logical.floatValue > 65f
            )
        }
    }
}
