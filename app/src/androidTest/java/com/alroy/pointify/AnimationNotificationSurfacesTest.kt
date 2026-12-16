package com.alroy.pointify

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import org.junit.Rule
import org.junit.Test

class AnimationNotificationSurfacesTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun theSameChannelControlIsReachableFromHomeAndFullSettings() {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("nav-Settings").fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("nav-Settings").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("home-animation-notification-settings")
            .performScrollTo()
            .assertIsDisplayed()

        compose.onNodeWithTag("nav-Settings").performTouchInput { doubleClick() }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("animation-notification-settings")
                .fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag("animation-notification-settings")
            .performScrollTo()
            .assertIsDisplayed()
    }
}
