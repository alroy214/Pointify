package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class CommunityNavigationOrderTest {
    @Test
    fun communityPrecedesSettingsInHomeAndNavigation() {
        assertEquals(
            listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Community, Screen.Settings),
            navigationOrder(true)
        )
        assertEquals(
            listOf(Screen.Home, Screen.Library, Screen.Editor, Screen.Settings),
            navigationOrder(false)
        )
    }

    @Test
    fun fifthHomeStageHasItsOwnReachableScrollTarget() {
        val geometry = StageGeometry.fromSizes(listOf(400, 800, 500, 300, 250), 20, 18, 700)
        val sections = navigationOrder(true)
        val community = sections.indexOf(Screen.Community)
        val settings = sections.indexOf(Screen.Settings)
        assertEquals(5, geometry.targets.size)
        assertEquals(community, geometry.active(geometry.targets[community]))
        assertEquals(community.toFloat(), geometry.progress(geometry.targets[community]), 0f)
        assertEquals(settings, geometry.active(geometry.maxScroll))
        assertEquals(settings.toFloat(), geometry.progress(geometry.maxScroll), 0f)
    }
}
