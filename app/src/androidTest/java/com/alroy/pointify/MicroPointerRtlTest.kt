package com.alroy.pointify

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.alroy.pointify.core.MicroPointerStyle
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.SavedPointer
import com.alroy.pointify.core.Shape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MicroPointerRtlTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun markerKeepsLegacyTopLeftAndFollowsBothPhysicalAxesInRtl() {
        val background = Color.Magenta
        val initial = PointerDesign(microPointer = true)
        val design = mutableStateOf(initial)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                val bounds = Modifier.size(64.dp)
                Box(bounds.background(background).testTag("micro-rtl-canvas")) {
                    MicroPointerMarker(bounds, design.value)
                }
            }
        }
        assertMarkerIsInHalf(background, lowerRight = false)
        compose.runOnIdle { design.value = initial.withClickX(.73f).withClickY(.69f) }
        assertMarkerIsInHalf(background, lowerRight = true)
    }

    @Test
    fun pickerKeepsItsSelectionOnCancelAndShowsSizeForArrowAndRoundedTag() {
        val design = mutableStateOf(PointerDesign(microPointer = true))
        val original = PointerDesign(shape = Shape.LinkHand, microPointer = true)
        val source = SavedPointer("saved-vector", "My Hand", original, createdLocally = false)
        val image = SavedPointer(
            "saved-image",
            "My Image",
            original.copy(imageId = "00000000-0000-4000-8000-000000000003")
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalMicroPointerProfiles provides listOf(source, image)
            ) {
                MicroPointerOption(design.value) { design.value = it }
            }
        }
        val size = compose.onNodeWithContentDescription("Micro cursor size")
        val shapes = compose.onNodeWithTag("micro-pointer-shape")
        size.assertExists()
        compose.onNodeWithTag("micro-pointer-preview").assertExists()
        shapes.performClick()
        compose.onNodeWithText("Arrow").assertIsSelected()
        compose.onNodeWithText("Dot").assertExists()
        compose.onNodeWithText("Diamond").assertExists()
        compose.onNodeWithText("Cancel", ignoreCase = true).performClick()
        size.assertExists()
        compose.onNodeWithTag("micro-pointer-preview").assertExists()

        shapes.performClick()
        compose.onNodeWithText("Rounded tag").performClick()
        size.assertExists()
        assertEquals(MicroPointerStyle.Rounded, design.value.microPointerStyle)
        shapes.performClick()
        compose.onNodeWithText("Rounded tag").assertIsSelected()
        compose.onNodeWithText("Inception mode").performClick()
        compose.onNodeWithText("My Image").performClick()
        compose.runOnIdle {
            assertEquals(image.design.imageId, design.value.localMicroPointerImage?.id)
            assertEquals(null, design.value.microPointerSavedShape)
        }
        shapes.performClick()
        compose.onNodeWithText("Inception mode").performClick()
        compose.onNodeWithText("My Hand").performClick()
        compose.runOnIdle {
            assertEquals(MicroPointerStyle.Saved, design.value.microPointerStyle)
            assertEquals(Shape.LinkHand, design.value.microPointerSavedShape)
            assertEquals(original, source.design)
        }
    }

    @Test
    fun previewFollowsToggleAndInceptionIsHiddenWithNoSavedCursors() {
        val design = mutableStateOf(PointerDesign())
        compose.setContent { MicroPointerOption(design.value) { design.value = it } }
        val preview = compose.onNodeWithTag("micro-pointer-preview")
        val size = compose.onNodeWithContentDescription("Micro cursor size")
        preview.assertDoesNotExist()
        size.assertDoesNotExist()
        compose.onNodeWithTag("micro-pointer-option").performClick()
        preview.assertExists()
        size.assertExists()
        compose.onNodeWithTag("micro-pointer-shape").performClick()
        compose.onNodeWithText("Inception mode").assertDoesNotExist()
        compose.onNodeWithText("Arrow").assertIsSelected()
    }

    private fun assertMarkerIsInHalf(background: Color, lowerRight: Boolean) {
        val pixels = compose.onNodeWithTag("micro-rtl-canvas").captureToImage().toPixelMap()
        var inExpectedHalf = 0
        var elsewhere = 0
        for (y in 0 until pixels.height) {
            for (x in 0 until pixels.width) {
                if (pixels[x, y] != background) {
                    val expected = if (lowerRight) {
                        x >= pixels.width / 2 && y >= pixels.height / 2
                    } else {
                        x < pixels.width / 2 && y < pixels.height / 2
                    }
                    if (expected) inExpectedHalf++ else elsewhere++
                }
            }
        }
        assertTrue(inExpectedHalf > 0)
        assertEquals(0, elsewhere)
    }
}
