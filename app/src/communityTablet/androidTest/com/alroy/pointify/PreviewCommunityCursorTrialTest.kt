package com.alroy.pointify

import android.view.PointerIcon
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import com.alroy.pointify.community.CommunityCategory
import com.alroy.pointify.community.CommunityDesignDetails
import com.alroy.pointify.community.CommunityPointer
import com.alroy.pointify.community.GalleryDesign
import com.alroy.pointify.community.GalleryState
import com.alroy.pointify.community.LocalCommunityCursorTrial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

class PreviewCommunityCursorTrialTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val shown = mutableStateOf(true)
    private lateinit var view: View

    @Test
    fun mouseHoverUsesNativeIconUntilTimeoutAndCanRestartAndStop() {
        mount(mouse = true)
        compose.onNodeWithTag("cursor-swatch").performMouseInput { moveTo(center) }
        val before = compose.runOnIdle { effectivePointerIcon() }
        compose.onNodeWithTag("community-try-cursor").performScrollTo().performClick()
        compose.onNodeWithTag("community-cursor-hover-trial").performScrollTo().assertIsDisplayed()
            .performMouseInput { moveTo(center + Offset(8f, 0f)) }
        compose.runOnIdle { assertNotEquals(before, effectivePointerIcon()) }
        compose.mainClock.advanceTimeBy(5_100)
        assertInactive()
        compose.onNodeWithTag("cursor-swatch").performMouseInput { moveTo(center) }
        compose.runOnIdle { assertEquals(before, effectivePointerIcon()) }
        compose.onNodeWithTag("community-try-cursor").performScrollTo().performClick()
        compose.onNodeWithTag("community-cursor-hover-trial").assertIsDisplayed()
        compose.onNodeWithTag("community-try-cursor").performScrollTo().performClick()
        assertInactive()
    }

    @Test
    fun leavingAndBackgroundingCancelWithoutRestartingTrial() {
        mount(mouse = true)
        compose.onNodeWithTag("community-try-cursor").performScrollTo().performClick()
        compose.runOnIdle { shown.value = false }
        assertInactive()
        compose.runOnIdle { shown.value = true }
        assertInactive()
        compose.onNodeWithTag("community-try-cursor").performScrollTo().performClick()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertInactive()
    }

    @Test
    fun noMouseHidesTrialButKeepsDesignVisible() {
        mount(mouse = false)
        compose.onNodeWithTag("community-try-cursor").assertDoesNotExist()
        compose.onNodeWithTag("cursor-swatch").assertIsDisplayed()
    }

    // Framework null and an explicit TYPE_ARROW both represent the default cursor.
    private fun effectivePointerIcon() =
        view.pointerIcon ?: PointerIcon.getSystemIcon(view.context, PointerIcon.TYPE_ARROW)

    private fun assertInactive() {
        compose.onNodeWithTag("community-cursor-hover-trial").assertDoesNotExist()
    }

    private fun mount(mouse: Boolean) {
        val design = GalleryDesign(
            "trial",
            "public-creator",
            "",
            "Triangle",
            "",
            CommunityCategory.CLASSIC,
            0,
            pointer = CommunityPointer("Arrow", -1, -16777216, 36.0, 1.0, 1.0, .2, .2)
        )
        compose.setContent {
            view = LocalView.current
            MaterialTheme {
                CompositionLocalProvider(
                    LocalCommunityCursorTrial provides { rememberCommunityCursorTrial(it, mouse) }
                ) {
                    if (shown.value) {
                        CommunityDesignDetails(
                            state = GalleryState(
                                designs = listOf(design),
                                selectedDesignId = design.id
                            ),
                            onBack = { shown.value = false },
                            onReport = {},
                            preview = { _, _ ->
                                Box(Modifier.fillMaxSize().testTag("cursor-swatch"))
                            }
                        )
                    }
                }
            }
        }
    }
}
