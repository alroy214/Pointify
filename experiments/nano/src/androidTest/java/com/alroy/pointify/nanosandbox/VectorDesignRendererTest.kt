package com.alroy.pointify.nanosandbox

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VectorDesignRendererTest {
    @Test fun rendersLayerColorsTransparencyAndHotspot() {
        val design = requireNotNull(VectorDesignParser.parse(
            "V1 32 96 0\nF FF0000 M 12 12 L 84 12 L 84 84 L 12 84 Z\nF 00FF00 M 36 36 L 60 36 L 60 60 L 36 60 Z"
        ))
        val result = VectorDesignRenderer.render(design, 2f)
        try {
            assertEquals(64, result.bitmap.width)
            assertEquals(64, result.bitmap.height)
            assertEquals(63, result.hotspotX)
            assertEquals(0, result.hotspotY)
            assertEquals(Color.TRANSPARENT, result.bitmap.getPixel(0, 0))
            assertEquals(Color.RED, result.bitmap.getPixel(16, 16))
            assertEquals(Color.GREEN, result.bitmap.getPixel(32, 32))
        } finally { result.bitmap.recycle() }
    }

    @Test fun rendersCurvesAndEvenOddHole() {
        val design = requireNotNull(VectorDesignParser.parse(
            "V1 48 48 48\nF FFFFFF M 0 48 Q 0 0 48 0 C 96 0 96 96 48 96 Q 0 96 0 48 Z M 36 36 L 60 36 L 60 60 L 36 60 Z"
        ))
        val result = VectorDesignRenderer.render(design, 1f)
        try {
            assertEquals(24, result.hotspotX)
            assertEquals(24, result.hotspotY)
            assertEquals(Color.TRANSPARENT, result.bitmap.getPixel(24, 24))
            assertEquals(Color.WHITE, result.bitmap.getPixel(24, 10))
        } finally { result.bitmap.recycle() }
    }
}
