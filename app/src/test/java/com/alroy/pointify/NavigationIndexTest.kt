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
    fun glassIndicatorFollowsContinuousScrubAndClampsAtEnds() {
        assertEquals(0f, navigationPosition(-10f, 76f, 4), .001f)
        assertEquals(.5f, navigationPosition(76f, 76f, 4), .001f)
        assertEquals(2.5f, navigationPosition(76f, 76f, 4, mirrored = true), .001f)
        assertEquals(3f, navigationPosition(400f, 76f, 4), .001f)
    }

    @Test
    fun rightToLeftInvertsHorizontalScrubOrder() {
        assertEquals(3, navigationIndex(0f, 76f, 4, mirrored = true))
        assertEquals(1, navigationIndex(152f, 76f, 4, mirrored = true))
        assertEquals(0, navigationIndex(304f, 76f, 4, mirrored = true))
    }

    @Test
    fun sectionScrollDurationIsBoundedAndSymmetric() {
        assertEquals(240, sectionScrollDurationMillis(0, 0, 1000))
        assertEquals(250, sectionScrollDurationMillis(100, 200, 1000))
        assertEquals(290, sectionScrollDurationMillis(800, 300, 1000))
        assertEquals(290, sectionScrollDurationMillis(300, 800, 1000))
        assertEquals(340, sectionScrollDurationMillis(0, 1200, 1000))
        assertEquals(340, sectionScrollDurationMillis(Int.MIN_VALUE, Int.MAX_VALUE, 1))
    }
}
