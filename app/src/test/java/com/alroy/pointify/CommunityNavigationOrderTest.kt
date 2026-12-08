package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class CommunityNavigationOrderTest {
    @Test
    fun communityPrecedesSettingsWithoutAddingHomeStage() {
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
    fun settingsIndicatorMapsToLastTabWithOrWithoutCommunity() {
        assertEquals(4f, navigationProgress(3f, true), 0f)
        assertEquals(3f, navigationProgress(3f, false), 0f)
        assertEquals(2f, navigationProgress(2f, true), 0f)
    }
}
