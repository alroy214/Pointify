package com.alroy.pointify.core
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
@RunWith(AndroidJUnit4::class)
class RendererTest {
    @Test fun allShapesProduceNativeIcons() { for(shape in Shape.entries) { val r=PointerRenderer.render(PointerDesign().withShape(shape),2f); assertEquals(56,r.bitmap.width); assertEquals(0,r.bitmap.getPixel(0,0)); assertTrue(r.x>=0 && r.x<r.bitmap.width); assertNotNull(r.icon()) } }
    @Test fun importedImagePreservesAspectRatioAndTransparentPadding() {
        val bitmap=android.graphics.Bitmap.createBitmap(80,40,android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        val d=PointerDesign(imageId="00000000-0000-0000-0000-000000000000",hotspotX=.5f,hotspotY=.5f)
        val r=PointerRenderer.render(d,2f,bitmap)
        assertEquals(0,r.bitmap.getPixel(28,0))
        assertEquals(android.graphics.Color.RED,r.bitmap.getPixel(28,28))
        assertEquals(28f,r.x,0f)
        assertNotNull(r.icon())
    }
}
