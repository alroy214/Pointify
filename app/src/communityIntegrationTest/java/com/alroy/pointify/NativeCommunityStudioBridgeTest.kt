package com.alroy.pointify

import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerLimits
import com.alroy.pointify.core.Shape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NativeCommunityStudioBridgeTest {
    @Test
    fun allNativeShapesRoundTrip() {
        Shape.entries.forEach { shape ->
            val original = PointerDesign().withShape(shape)
            assertEquals(original, original.toCommunityPointer().toNativePointer())
        }
    }

    @Test
    fun nativeBoundsRoundTrip() {
        val original = PointerDesign(
            sizeDp = PointerLimits.SIZE.endInclusive,
            strokeDp = PointerLimits.STROKE.endInclusive,
            opacity = PointerLimits.OPACITY.start,
            hotspotX = PointerLimits.HOTSPOT.endInclusive
        )
        assertEquals(original, original.toCommunityPointer().toNativePointer())
    }

    @Test
    fun invalidLocalBoundsAreNotSilentlyClamped() {
        val invalid = PointerDesign(sizeDp = Float.NaN)
        assertThrows(IllegalArgumentException::class.java) { invalid.toCommunityPointer() }
    }

    @Test
    fun communityFavoriteIdIsStableAndDesignSpecific() {
        assertEquals(communityLocalId("a_1"), communityLocalId("a_1"))
        assertNotEquals(communityLocalId("a_1"), communityLocalId("a_2"))
    }

    @Test
    fun revisionBindsIdentityAndContent() {
        val bytes = "reviewed".toByteArray()
        val first = reviewedSourceId("one", bytes)
        assertEquals(first, reviewedSourceId("one", bytes.copyOf()))
        assertNotEquals(first, reviewedSourceId("two", bytes))
        assertNotEquals(first, reviewedSourceId("one", "edited".toByteArray()))
    }
}
