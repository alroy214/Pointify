package com.alroy.pointify.core

/** Still-pointer animation modes. Animated Expert media uses its own playback. */
internal enum class CursorMotionMode {
    Off,
    WhileMoving,
    AlsoAtRest,
}

internal fun legacyCursorMotionMode(enabled: Boolean): CursorMotionMode =
    if (enabled) CursorMotionMode.AlsoAtRest else CursorMotionMode.Off

internal class WindowMouseMovement(private val idleGraceMs: Long = 140L) {
    private var lastX: Float? = null
    private var lastY: Float? = null
    private var expiry = 0L

    fun moved(x: Float, y: Float, nowMs: Long): Long {
        if (!x.isFinite() || !y.isFinite() || nowMs < 0L) return expiry
        if (x != lastX || y != lastY) {
            lastX = x
            lastY = y
            expiry = nowMs + idleGraceMs
        }
        return expiry
    }

    fun clear() {
        lastX = null
        lastY = null
        expiry = 0L
    }
}

internal enum class MotionPlaybackStep { Animate, RestoreStatic, Wait }

internal fun motionPlaybackStep(
    motionAllowed: Boolean,
    animatedFrameVisible: Boolean
): MotionPlaybackStep =
    when {
        motionAllowed -> MotionPlaybackStep.Animate
        animatedFrameVisible -> MotionPlaybackStep.RestoreStatic
        else -> MotionPlaybackStep.Wait
    }
