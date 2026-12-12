package com.alroy.pointify.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.util.Log
import com.alroy.pointify.core.StudioStore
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
                // Display registration may trail the cable event.
                delay(SETTLE_MS)
                AdaptiveScalingService.startIfNeeded(app, StudioStore(app).states.first())
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "PointifyScaling"
        const val SETTLE_MS = 1_000L
        val ACTIONS = setOf(
            "android.intent.action.HDMI_PLUGGED",
            UsbManager.ACTION_USB_DEVICE_ATTACHED,
            UsbManager.ACTION_USB_DEVICE_DETACHED
        )
    }
}
