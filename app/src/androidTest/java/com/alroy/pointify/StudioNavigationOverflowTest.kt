package com.alroy.pointify

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioNavigationOverflowTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun narrowBottomBarScrollsToSettingsAndKeepsIndicatorInsideTab() {
        val selected = mutableStateOf(Screen.Home)
        var doubleTapTimeout = 0L
        compose.setContent {
            doubleTapTimeout = LocalViewConfiguration.current.doubleTapTimeoutMillis
            MaterialTheme {
                Box(Modifier.size(width = 260.dp, height = 150.dp)) {
                    StudioBottomBar(
                        glassNavigationOrder().indexOf(selected.value).toFloat(),
                        selected.value,
                        { selected.value = it },
                        {}
                    )
                }
            }
        }

        compose.onNodeWithTag("navigation-track").performTouchInput { swipeLeft() }
        val settings = compose.onNodeWithTag("nav-Settings")
        settings.assertIsDisplayed().performClick()
        // CombinedClickable waits out a possible second tap before it selects the destination.
        compose.mainClock.advanceTimeBy(doubleTapTimeout)
        compose.mainClock.advanceTimeByFrame()
        settings.assertIsSelected()
        val tab = settings.fetchSemanticsNode().boundsInRoot
        val pill = compose.onNodeWithTag("navigation-indicator").fetchSemanticsNode().boundsInRoot
        assertTrue(pill.left > tab.left && pill.right < tab.right)
    }

    @Test
    fun shortRailScrollsToLastTabWithoutCroppingItsSelectionPill() {
        val selected = mutableStateOf(Screen.Home)
        var doubleTapTimeout = 0L
        compose.setContent {
            doubleTapTimeout = LocalViewConfiguration.current.doubleTapTimeoutMillis
            MaterialTheme {
                Box(Modifier.size(width = 360.dp, height = 220.dp)) {
                    StudioRail(
                        glassNavigationOrder().indexOf(
                            selected.value
                        ).toFloat(),
                        selected.value,
                        {
                            selected.value =
                                it
                        },
                        {}
                    )
                }
            }
        }

        compose.onNodeWithTag("navigation-rail-track").performTouchInput { swipeUp() }
        val settings = compose.onNodeWithTag("nav-Settings")
        settings.assertIsDisplayed().performClick()
        // CombinedClickable waits out a possible second tap before it selects the destination.
        compose.mainClock.advanceTimeBy(doubleTapTimeout)
        compose.mainClock.advanceTimeByFrame()
        settings.assertIsSelected()
        val tab = settings.fetchSemanticsNode().boundsInRoot
        val pill = compose.onNodeWithTag(
            "navigation-rail-indicator"
        ).fetchSemanticsNode().boundsInRoot
        assertTrue(pill.top > tab.top && pill.bottom < tab.bottom)
    }

    @Test
    fun railDragKeepsTheReleaseOriginWhileTheDestinationPositions() {
        val selected = mutableStateOf(Screen.Home)
        var requested: Screen? = null
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(width = 360.dp, height = 520.dp)) {
                    StudioRail(
                        glassNavigationOrder().indexOf(selected.value).toFloat(),
                        selected.value,
                        { requested = it },
                        {}
                    )
                }
            }
        }
        val track = compose.onNodeWithTag("navigation-rail-track")
        val top = track.fetchSemanticsNode().boundsInRoot.top
        val target = compose.onNodeWithTag("nav-Editor").fetchSemanticsNode().boundsInRoot.center.y
        val pill = compose.onNodeWithTag("navigation-rail-indicator")
        val initial = pill.fetchSemanticsNode().boundsInRoot.center.y

        compose.mainClock.autoAdvance = false
        try {
            track.performTouchInput {
                down(Offset(center.x, initial - top))
                moveTo(Offset(center.x, target - top))
            }
            compose.mainClock.advanceTimeByFrame()
            val held = pill.fetchSemanticsNode().boundsInRoot.center.y
            assertEquals(target, held, 2f)
            track.performTouchInput { up() }
            compose.mainClock.advanceTimeByFrame()
            // Selection is deliberately delayed: the rail must not snap all the way to Home.
            val released = pill.fetchSemanticsNode().boundsInRoot.center.y
            assertTrue(released > (initial + held) / 2f)
            compose.runOnIdle {
                assertEquals(Screen.Editor, requested)
                selected.value = Screen.Editor
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        assertEquals(target, pill.fetchSemanticsNode().boundsInRoot.center.y, 2f)
    }

    @Test
    fun transitionEmphasizesOnlyTheDestinationAndClearsWhenReady() {
        val selected = mutableStateOf(Screen.Home)
        val transitioning = mutableStateOf<Screen?>(null)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(width = 400.dp, height = 150.dp)) {
                    StudioBottomBar(
                        glassNavigationOrder().indexOf(selected.value).toFloat(),
                        selected.value,
                        {
                        },
                        {},
                        transitioning.value
                    )
                }
            }
        }
        val target = compose.onNodeWithTag("navigation-transition-Settings", useUnmergedTree = true)
        target.assertDoesNotExist()
        compose.onNodeWithTag("navigation-track").performTouchInput { swipeLeft() }
        compose.onNodeWithTag("nav-Settings").assertIsDisplayed()
        compose.runOnIdle { transitioning.value = Screen.Settings }
        target.assertIsDisplayed()
        compose.onNodeWithTag("nav-Home").assertIsSelected()
        compose.runOnIdle {
            selected.value = Screen.Settings
            transitioning.value = null
        }
        target.assertDoesNotExist()
        compose.onNodeWithTag("nav-Settings").assertIsSelected()
    }

    @Test
    fun restingRailIndicatorUsesTheSameMarginAtItsSidesAndEnd() {
        val selected = mutableStateOf(Screen.Home)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.size(width = 360.dp, height = 450.dp)) {
                    StudioRail(
                        glassNavigationOrder().indexOf(
                            selected.value
                        ).toFloat(),
                        selected.value,
                        {
                        },
                        {}
                    )
                }
            }
        }

        val rail = compose.onNodeWithTag("navigation-rail-glass")
        val indicator = compose.onNodeWithTag("navigation-rail-indicator")
        val expectedInset = with(compose.density) { 12.dp.toPx() }
        val initial = rail.fetchSemanticsNode().boundsInRoot
        val first = indicator.fetchSemanticsNode().boundsInRoot
        assertEquals(expectedInset, first.left - initial.left, 2f)
        assertEquals(expectedInset, initial.right - first.right, 2f)
        assertEquals(expectedInset, first.top - initial.top, 2f)

        compose.runOnIdle { selected.value = Screen.Settings }
        compose.waitForIdle()
        val last = indicator.fetchSemanticsNode().boundsInRoot
        assertEquals(expectedInset, last.left - initial.left, 2f)
        assertEquals(expectedInset, initial.right - last.right, 2f)
        assertEquals(expectedInset, initial.bottom - last.bottom, 2f)
    }
}
