package com.alroy.pointify

import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import com.alroy.pointify.engine.StudioMouseMotion

/** Observe only ordinary mouse events routed to our own focused Android window. */
abstract class MouseMotionActivity : ComponentActivity() {
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        observeMouseMovement(event)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        observeMouseMovement(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) StudioMouseMotion.clear()
    }

    override fun onPause() {
        StudioMouseMotion.clear()
        super.onPause()
    }

    private fun observeMouseMovement(event: MotionEvent) {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE) || !hasWindowFocus() ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) {
            return
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_EXIT, MotionEvent.ACTION_CANCEL -> StudioMouseMotion.clear()
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 0) StudioMouseMotion.moved(event.rawX, event.rawY)
            }
            else -> Unit
        }
    }
}
