package com.alroy.pointify.core
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class RendererTest {
    @Test fun allShapesProduceNativeIcons() {
        for (shape in Shape.entries) {
            val r = PointerRenderer.render(PointerDesign().withShape(shape), 2f)
            assertEquals(56, r.bitmap.width)
            assertEquals(0, r.bitmap.getPixel(0, 0))
            assertTrue(r.x >= 0 && r.x < r.bitmap.width)
            assertNotNull(r.icon())
        }
    }

    @Test fun externalMagnificationScalesBitmapAndClickPointTogether() {
        val design = PointerDesign()
        val base = PointerRenderer.render(design, 2f)
        val enlarged = PointerRenderer.render(design, 2f * 1.5f)
        assertEquals(56, base.bitmap.width)
        assertEquals(84, enlarged.bitmap.width)
        assertEquals(base.x * 1.5f, enlarged.x, .001f)
        assertEquals(base.y * 1.5f, enlarged.y, .001f)
        assertNotNull(enlarged.icon())
    }

    @Test fun importedImagePreservesAspectRatioAndTransparentPadding() {
        val bitmap = android.graphics.Bitmap.createBitmap(
            80,
            40,
            android.graphics.Bitmap.Config.ARGB_8888
        )
        bitmap.eraseColor(android.graphics.Color.RED)
        val d =
            PointerDesign(
                imageId = "00000000-0000-0000-0000-000000000000",
                hotspotX = .5f,
                hotspotY = .5f
            )
        val r = PointerRenderer.render(d, 2f, bitmap)
        assertEquals(0, r.bitmap.getPixel(28, 0))
        assertEquals(android.graphics.Color.RED, r.bitmap.getPixel(28, 28))
        assertEquals(28f, r.x, 0f)
        assertNotNull(r.icon())
    }
}
