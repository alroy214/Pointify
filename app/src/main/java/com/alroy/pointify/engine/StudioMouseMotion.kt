package com.alroy.pointify.engine

import android.os.SystemClock
import com.alroy.pointify.core.WindowMouseMovement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Activity-delivered mouse movement only. Never observes another app, the launcher,
 * an unfocused display, or a system-wide input monitor.
 */
internal object StudioMouseMotion {
    private val detector = WindowMouseMovement()
    private val expiry = MutableStateFlow(0L)
    val activeUntil = expiry.asStateFlow()

    fun moved(x: Float, y: Float) {
        expiry.value = detector.moved(x, y, SystemClock.elapsedRealtime())
    }

    fun clear() {
        detector.clear()
        expiry.value = 0L
    }

    fun moving(nowMs: Long): Boolean = nowMs < expiry.value
}
