package com.alroy.pointify.core
import org.junit.Test
import org.junit.Assert.*
class PointerDesignTest {
    @Test fun invalidValuesAreClamped() { val p=PointerDesign(sizeDp=Float.NaN,strokeDp=-10f,opacity=2f,hotspotX=1f,hotspotY=Float.POSITIVE_INFINITY).validated(); assertEquals(28f,p.sizeDp,0f); assertEquals(0f,p.strokeDp,0f); assertEquals(1f,p.opacity,0f); assertEquals(.99f,p.hotspotX,0f); assertEquals(.12f,p.hotspotY,0f) }
    @Test fun centeredShapesHaveCenteredHotspot() { assertEquals(.5f,PointerDesign().withShape(Shape.Ring).hotspotX,0f); assertEquals(.12f,PointerDesign().withShape(Shape.Ring).withShape(Shape.Arrow).hotspotY,0f) }
    @Test fun externalScaleCanReducePointer() {
        val d = PointerDesign(sizeDp = 28f)
        assertEquals(56, PointerRenderer.pixelSize(d, PointerRenderer.effectiveDensity(2f, false, .5f)))
        assertEquals(28, PointerRenderer.pixelSize(d, PointerRenderer.effectiveDensity(2f, true, .5f)))
        assertEquals(14, PointerRenderer.pixelSize(d, PointerRenderer.effectiveDensity(2f, true, .25f)))
    }
}
