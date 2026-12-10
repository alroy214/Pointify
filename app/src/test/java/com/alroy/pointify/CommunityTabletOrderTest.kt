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
}
