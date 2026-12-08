package com.alroy.pointify.core
import org.junit.Assert.assertEquals
import org.junit.Test
class PointerDesignTest {
    @Test fun invalidValuesAreClamped() {
        val p = PointerDesign(
            sizeDp = Float.NaN,
            strokeDp = -10f,
            opacity = 2f,
            hotspotX = 1f,
            hotspotY = Float.POSITIVE_INFINITY
        ).validated()
        assertEquals(28f, p.sizeDp, 0f)
        assertEquals(0f, p.strokeDp, 0f)
        assertEquals(1f, p.opacity, 0f)
        assertEquals(.99f, p.hotspotX, 0f)
        assertEquals(.12f, p.hotspotY, 0f)
    }

    @Test fun centeredShapesHaveCenteredHotspot() {
        assertEquals(.5f, PointerDesign().withShape(Shape.Ring).hotspotX, 0f)
        assertEquals(
            .12f,
            PointerDesign().withShape(Shape.Ring).withShape(Shape.Arrow).hotspotY,
            0f
        )
    }

    @Test fun externalScaleCanReducePointer() {
        val d = PointerDesign(sizeDp = 28f)
        assertEquals(
            56,
            PointerRenderer.pixelSize(d, PointerRenderer.effectiveDensity(2f, false, .5f))
        )
        assertEquals(
            28,
            PointerRenderer.pixelSize(d, PointerRenderer.effectiveDensity(2f, true, .5f))
        )
        assertEquals(
            14,
            PointerRenderer.pixelSize(d, PointerRenderer.effectiveDensity(2f, true, .25f))
        )
    }

    @Test fun externalScaleInheritsUntilExplicitlyOverridden() {
        val design = PointerDesign(defaultScale = 1.25f)
        assertEquals(1.25f, design.externalScale, 0f)
        val custom = design.copy(externalScaleOverride = .75f)
        assertEquals(.75f, custom.copy(defaultScale = 1.5f).externalScale, 0f)
        val inherited = custom.copy(defaultScale = 1.5f, externalScaleOverride = null)
        assertEquals(1.5f, inherited.externalScale, 0f)
    }

    @Test fun effectiveSizeControlsPreserveLegacyProfiles() {
        val legacy = PointerDesign(sizeDp = 30f, defaultScale = .7f, externalScaleOverride = .6f)
        assertEquals(21f, legacy.baseSizeDp, .001f)
        assertEquals(.6f / .7f, legacy.externalMultiplier, .001f)
        val changed = legacy.withBaseSizeDp(28f)
        assertEquals(28f, changed.baseSizeDp, .001f)
        assertEquals(legacy.externalMultiplier, changed.externalMultiplier, .001f)
        val inherited = legacy.withExternalMultiplier(1f)
        assertEquals(legacy.defaultScale, inherited.externalScale, 0f)
        assertEquals(null, inherited.externalScaleOverride)
    }

    @Test fun displayProfilesUseTheirOwnScale() {
        assertEquals(2f, PointerRenderer.profileDensity(2f, false, 1f, .5f), 0f)
        assertEquals(.75f, PointerRenderer.profileDensity(1.5f, true, 1f, .5f), 0f)
        assertEquals(1.5f, PointerRenderer.profileDensity(2f, false, .75f, .5f), 0f)
    }
}
