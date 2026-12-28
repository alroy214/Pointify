package com.alroy.pointify

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import com.alroy.pointify.core.PointerDesign
import com.alroy.pointify.core.PointerRequest
import com.alroy.pointify.core.StudioStore
import com.alroy.pointify.engine.PointerRequests
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class StudioPointerHostTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun nativeHostOnlyDelegatesMouseArrowToCurrentSystemDefault() {
        compose.runOnIdle {
            val context = compose.activity
            val host = StudioPointerHost(context)
            val child = View(context)
            host.addView(child, FrameLayout.LayoutParams(100, 100))
            val spec = View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY)
            host.measure(spec, spec)
            host.layout(0, 0, 100, 100)
            val arrow = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_ARROW)
            val text = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_TEXT)
            val drag = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_GRABBING)
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            val custom = PointerIcon.create(bitmap, 2f, 2f)
            val mouse = hover(50f, 50f)
            val stylus = hover(50f, 50f, InputDevice.SOURCE_STYLUS, MotionEvent.TOOL_TYPE_STYLUS)
            try {
                child.pointerIcon = arrow
                if (Build.VERSION.SDK_INT >= 35) {
                    assertNull(host.onResolvePointerIcon(mouse, 0))
                } else {
                    assertEquals(arrow, host.onResolvePointerIcon(mouse, 0))
                }
                assertEquals(
                    child.onResolvePointerIcon(stylus, 0),
                    host.onResolvePointerIcon(stylus, 0)
                )
                for (icon in listOf(text, drag, custom)) {
                    child.pointerIcon = icon
                    assertEquals(icon, host.onResolvePointerIcon(mouse, 0))
                }
                child.pointerIcon = arrow
                // A reset from any descendant shape must hand control back, not
                // retain a stale static image while adaptive/animation changes.
                if (Build.VERSION.SDK_INT >= 35) assertNull(host.onResolvePointerIcon(mouse, 0))
            } finally {
                mouse.recycle()
                stylus.recycle()
                bitmap.recycle()
            }
        }
    }

    @Test
    fun installedStudioHostKeepsOwnersLayoutAndSelectedStateAcrossExit() {
        val activity = compose.activity
        val store = StudioStore(activity)
        val original = runBlocking { store.states.first() }
        val selected = PointerRequest(PointerDesign(), 1f)
        try {
            // Test fixture only. No Samsung engine or global pointer request.
            runBlocking {
                store.change {
                    it.copy(
                        lastPointerRequest = selected,
                        disabledPointerRequest = null,
                        adaptiveScalingEnabled = false
                    )
                }
            }
            compose.onNodeWithTag("nav-Settings").assertIsDisplayed()
            val nativeRevision = PointerRequests.nativeRevision
            compose.runOnIdle {
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                val root = content.getChildAt(0)
                if (Build.VERSION.SDK_INT < 35) {
                    assertTrue(root is ComposeView)
                    return@runOnIdle
                }
                assertTrue(root is StudioPointerHost)
                val host = root as StudioPointerHost
                val composeView = host.getChildAt(0) as ComposeView
                assertEquals(1, host.childCount)
                assertTrue(host.width > 0 && host.height > 0)
                assertEquals(host.width, composeView.width)
                assertEquals(host.height, composeView.height)
                assertSame(activity, composeView.findViewTreeLifecycleOwner())
                assertSame(activity, composeView.findViewTreeViewModelStoreOwner())
                assertSame(activity, composeView.findViewTreeSavedStateRegistryOwner())
                assertNotNull(composeView.rootWindowInsets)
                assertNativeMouseResolution(activity, host, composeView)
            }
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(selected, runBlocking { store.states.first().lastPointerRequest })
            assertEquals(nativeRevision, PointerRequests.nativeRevision)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(selected, runBlocking { store.states.first().lastPointerRequest })
            assertEquals(nativeRevision, PointerRequests.nativeRevision)
        } finally {
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            runBlocking { store.change { original } }
        }
    }

    private fun assertNativeMouseResolution(
        activity: MainActivity,
        host: StudioPointerHost,
        composeView: ComposeView
    ) {
        // Exercise the actual Activity host's native mouse resolution.
        // Compose owns its internal Android view; setting its ordinary
        // View pointer icon reproduces the explicit-arrow reset.
        val composeOwner = composeView.getChildAt(0)
        val before = composeOwner.pointerIcon
        val mouse = hover(host.width / 2f, host.height / 2f)
        try {
            composeOwner.pointerIcon =
                PointerIcon.getSystemIcon(activity, PointerIcon.TYPE_ARROW)
            assertNull(host.onResolvePointerIcon(mouse, 0))
            val text = PointerIcon.getSystemIcon(activity, PointerIcon.TYPE_TEXT)
            composeOwner.pointerIcon = text
            assertEquals(text, host.onResolvePointerIcon(mouse, 0))
        } finally {
            composeOwner.pointerIcon = before
            mouse.recycle()
        }
    }

    private fun hover(
        x: Float,
        y: Float,
        source: Int = InputDevice.SOURCE_MOUSE,
        tool: Int = MotionEvent.TOOL_TYPE_MOUSE
    ): MotionEvent {
        val now = SystemClock.uptimeMillis()
        val property = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = tool
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
        }
        return MotionEvent.obtain(
            now, now, MotionEvent.ACTION_HOVER_MOVE, 1,
            arrayOf(property), arrayOf(coordinates),
            0, 0, 1f, 1f, 0, 0, source, 0
        )
    }
}
