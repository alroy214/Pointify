package com.alroy.pointify

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherIconLayersTest {
    @Test
    fun bothLauncherIconsHaveIndependentAndMaskSafeLayers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (id in listOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round)) {
            val icon = context.getDrawable(id) as AdaptiveIconDrawable
            verifyTransparentMark(icon.foreground)
            val background = raster(icon.background)
            try {
                for (coordinate in listOf(0, CENTER, EDGE - 1)) {
                    assertEquals(255, Color.alpha(background.getPixel(0, coordinate)))
                    assertEquals(255, Color.alpha(background.getPixel(EDGE - 1, coordinate)))
                }
            } finally {
                background.recycle()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                verifyTransparentMark(requireNotNull(icon.monochrome))
            }
        }
    }

    private fun verifyTransparentMark(drawable: Drawable) {
        val bitmap = raster(drawable)
        try {
            assertEquals(0, Color.alpha(bitmap.getPixel(0, 0)))
            var logoPixels = 0
            for (y in 0 until EDGE) {
                for (x in 0 until EDGE) {
                    if (Color.alpha(bitmap.getPixel(x, y)) >= SOLID_ENOUGH) {
                        logoPixels++
                        assertTrue("Ink exceeds horizontal safe zone: $x", x in SAFE_ZONE)
                        assertTrue("Ink exceeds vertical safe zone: $y", y in SAFE_ZONE)
                        val dx = (x + .5f - CENTER) / MASK_RADIUS
                        val dy = (y + .5f - CENTER) / MASK_RADIUS
                        assertTrue("Circular mask clips ($x, $y)", dx * dx + dy * dy <= 1f)
                        assertTrue(
                            "Squircle mask clips ($x, $y)",
                            dx * dx * dx * dx + dy * dy * dy * dy <= 1f
                        )
                    }
                }
            }
            assertTrue("No adaptive foreground artwork", logoPixels > MIN_LOGO_PIXELS)
        } finally {
            bitmap.recycle()
        }
    }

    private fun raster(drawable: Drawable): Bitmap =
        Bitmap.createBitmap(EDGE, EDGE, Bitmap.Config.ARGB_8888).also { bitmap ->
            drawable.setBounds(0, 0, EDGE, EDGE)
            drawable.draw(Canvas(bitmap))
        }

    private companion object {
        const val EDGE = 108
        const val CENTER = EDGE / 2
        const val MASK_RADIUS = 36f
        const val SOLID_ENOUGH = 128
        const val MIN_LOGO_PIXELS = 250
        val SAFE_ZONE = 21..86
    }
}
