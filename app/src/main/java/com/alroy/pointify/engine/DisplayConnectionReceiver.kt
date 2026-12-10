package com.alroy.pointify.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.util.Log
import com.alroy.pointify.core.StudioStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Best-effort wake-up probe. Neither delivery nor foreground start is guaranteed. */
class DisplayConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!AdaptiveScalingService.isSupported() || intent.action !in ACTIONS) return
        Log.i(TAG, "Connection broadcast: ${intent.action}")
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = StudioStore(app)
                // Registering an external DeX display can take longer than the cable event.
                for (waitMs in DISPLAY_SETTLE_STEPS_MS) {
                    delay(waitMs)
                    val result = AdaptiveScalingService.startIfNeeded(app, store.states.first())
                    if (result != ScalingStartResult.AWAITING_DISPLAY) {
                        break
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IllegalStateException) {
                reportFailure(error)
            } catch (error: IllegalArgumentException) {
                reportFailure(error)
            } catch (error: SecurityException) {
                reportFailure(error)
            } finally {
                pending.finish()
            }
        }
    }

    private fun reportFailure(error: Exception) {
        Log.w(TAG, "Display connection check stopped", error)
    }

    private companion object {
        const val TAG = "PointifyScaling"
        val DISPLAY_SETTLE_STEPS_MS = listOf(250L, 750L, 1_250L, 1_750L)
        val ACTIONS = setOf(
            "android.intent.action.HDMI_PLUGGED",
            UsbManager.ACTION_USB_DEVICE_ATTACHED,
            UsbManager.ACTION_USB_DEVICE_DETACHED
        )
    }
}
