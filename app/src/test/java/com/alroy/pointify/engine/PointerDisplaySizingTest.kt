package com.alroy.pointify.engine

import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PointerDisplaySizingTest {
    private val design = PointerDesign(sizeDp = 20f, defaultScale = 1.2f)
        .withExternalMultiplier(1.25f)

    @Test
    fun explicitExternalOverrideReplacesGenericFactorWithoutAffectingTablet() {
        val scales = mapOf("tablet" to 0.9f, "external" to 1.8f)
        val external = exactDisplayScaleOverride("external", scales)
        val tablet = exactDisplayScaleOverride("tablet", scales)
        assertEquals(
            36,
            PointerRenderer.pixelSize(design, displayPointerDensity(design, 1f, true, external))
        )
        assertEquals(
            36,
            PointerRenderer.pixelSize(design, displayPointerDensity(design, 2f, false, tablet))
        )
    }

    @Test
    fun ambiguousDisplayDoesNotBorrowAnotherScreenOverride() {
        val scales = mapOf("unrelated" to 0.9f)
        val missing = exactDisplayScaleOverride(null, scales)
        assertNull(missing)
        assertNull(exactDisplayScaleOverride("other", scales))
        assertEquals(
            30,
            PointerRenderer.pixelSize(design, displayPointerDensity(design, 1f, true, missing))
        )
        assertEquals(
            48,
            PointerRenderer.pixelSize(design, displayPointerDensity(design, 2f, false, missing))
        )
    }
}
