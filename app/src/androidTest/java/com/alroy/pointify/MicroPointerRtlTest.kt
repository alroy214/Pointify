package com.alroy.pointify

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.PointerDesign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MicroPointerRtlTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun markerRendersInPhysicalTopLeftEvenInRtl() {
        val background = Color.Magenta
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                val bounds = Modifier.size(64.dp)
                Box(bounds.background(background).testTag("micro-rtl-canvas")) {
                    MicroPointerMarker(bounds, PointerDesign(microPointer = true))
                }
            }
        }
        val pixels = compose.onNodeWithTag("micro-rtl-canvas").captureToImage().toPixelMap()
        var leftTop = 0
        var elsewhere = 0
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                if (pixels[x, y] != background) {
                    if (x < pixels.width / 2 && y < pixels.height / 2) leftTop++ else elsewhere++
                }
            }
        }
        assertTrue(leftTop > 0)
        assertEquals(0, elsewhere)
    }
}
