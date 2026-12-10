package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationIndexTest {
    @Test
    fun mapsScrubBoundariesAndOutsideTrackWithoutLosingEndTabs() {
        assertEquals(0, navigationIndex(-12f, 76f, 4))
        assertEquals(0, navigationIndex(75.99f, 76f, 4))
        assertEquals(1, navigationIndex(76f, 76f, 4))
        assertEquals(3, navigationIndex(999f, 76f, 4))
    }

    @Test
    fun rightToLeftInvertsHorizontalScrubOrder() {
        assertEquals(3, navigationIndex(0f, 76f, 4, mirrored = true))
        assertEquals(1, navigationIndex(152f, 76f, 4, mirrored = true))
        assertEquals(0, navigationIndex(304f, 76f, 4, mirrored = true))
    }
}
