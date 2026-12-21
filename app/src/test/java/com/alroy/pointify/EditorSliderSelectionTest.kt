package com.alroy.pointify

import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSliderSelectionTest {
    @Test
    fun explicitEditsSaveTheExactDisplayedRecipeValues() {
        val original = PointerDesign()
        val sizeDp = SliderValueFormat.SizeDp
        val outlineDp = SliderValueFormat.OutlineDp
        val percent = SliderValueFormat.Percent
        val initialSize = editorSliderSelection(34.13f, original.baseSizeRange, sizeDp)
        val outline = editorSliderSelection(2.431f, PointerLimits.STROKE, outlineDp)
        val x = editorSliderSelection(18.14f, PointerLimits.HOTSPOT_PERCENT, percent)
        val y = editorSliderSelection(9.92f, PointerLimits.HOTSPOT_PERCENT, percent)
        val edited = original.withBaseSizeDp(initialSize).copy(strokeDp = outline)
            .withClickX(x / PointerLimits.PERCENT).withClickY(y / PointerLimits.PERCENT).validated()

        assertEquals(34f.toBits(), edited.baseSizeDp.toBits())
        assertEquals(2.4f.toBits(), edited.strokeDp.toBits())
        assertEquals(0.18f.toBits(), edited.clickX.toBits())
        assertEquals(0.10f.toBits(), edited.clickY.toBits())
        assertEquals(PointerLimits.DEFAULT_STROKE_DP.toBits(), original.strokeDp.toBits())
    }

    @Test
    fun roundingDoesNotSelectOutsideARescaledDesignRange() {
        val scaled = PointerDesign(defaultScale = 0.27f)
        val range = scaled.baseSizeRange
        val low = editorSliderSelection(range.start, range, SliderValueFormat.SizeDp)
        val high = editorSliderSelection(range.endInclusive, range, SliderValueFormat.SizeDp)

        assertTrue(low in range)
        assertTrue(high in range)
        assertEquals(5f.toBits(), low.toBits())
        assertEquals(17f.toBits(), high.toBits())
    }

    @Test
    fun transparencyAndHotspotUseWholeDisplayedPercent() {
        val transparency = editorSliderSelection(
            13.49f,
            PointerLimits.TRANSPARENCY_PERCENT,
            SliderValueFormat.Percent
        )
        assertEquals(13f.toBits(), transparency.toBits())
        val hotspot = editorSliderSelection(
            100f,
            PointerLimits.HOTSPOT_PERCENT,
            SliderValueFormat.Percent
        )
        assertEquals(99f.toBits(), hotspot.toBits())
    }
}
