package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class CommunityTabletOrderTest {
    @Test
    fun optionalTabDoesNotAddAnAnchorToHome() {
        assertEquals(
            listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Settings),
            homeSections
        )
        assertEquals(homeSections, glassNavigationOrder(false))
        assertEquals(
            listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Community, Screen.Settings),
            glassNavigationOrder(true)
        )
        assertEquals(3f, glassNavigationProgress(3f, false), 0f)
        assertEquals(4f, glassNavigationProgress(3f, true), 0f)
    }

    @Test
    fun explicitTargetsIgnoreIntermediateContentScrollButManualScrollingStillTracks() {
        for (progress in listOf(0f, .45f, 1.5f, 2.8f, 3f)) {
            assertEquals(1f, studioIndicatorTarget(Screen.Home, progress, Screen.Library, true), 0f)
            assertEquals(
                1f,
                studioIndicatorTarget(Screen.Community, progress, Screen.Library, true),
                0f
            )
            assertEquals(
                4f,
                studioIndicatorTarget(Screen.Home, progress, Screen.Settings, true),
                0f
            )
        }
        assertEquals(0f, studioIndicatorTarget(Screen.Home, 2.8f, Screen.Home, true), 0f)
        assertEquals(3.5f, studioIndicatorTarget(Screen.Home, 2.75f, null, true), 0f)
        assertEquals(2.75f, studioIndicatorTarget(Screen.Home, 2.75f, null, false), 0f)
        assertEquals(3f, studioIndicatorTarget(Screen.Community, .45f, null, true), 0f)
    }
}
