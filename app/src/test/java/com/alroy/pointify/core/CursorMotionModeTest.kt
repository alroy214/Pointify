package com.alroy.pointify.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CursorMotionModeTest {
    @Test
    fun compatibilityMapsOldOnToAtRestAndOldOffToOff() {
        assertEquals(CursorMotionMode.Off, legacyCursorMotionMode(false))
        assertEquals(CursorMotionMode.AlsoAtRest, legacyCursorMotionMode(true))
    }

    @Test
    fun identicalPositionsDoNotExtendTheMotionWindowAndFocusLossClearsIt() {
        val motion = WindowMouseMovement(idleGraceMs = 140L)
        assertEquals(1140L, motion.moved(3f, 9f, 1000L))
        assertEquals(1140L, motion.moved(3f, 9f, 1120L))
        assertEquals(1270L, motion.moved(4f, 9f, 1130L))
        assertEquals(1270L, motion.moved(Float.NaN, 9f, 1170L))
        motion.clear()
        assertEquals(1440L, motion.moved(4f, 9f, 1300L))
    }

    @Test
    fun movingOnlyRestoresOneStaticFrameWhenMovementStops() {
        assertEquals(MotionPlaybackStep.Wait, motionPlaybackStep(false, false))
        assertEquals(MotionPlaybackStep.Animate, motionPlaybackStep(true, false))
        assertEquals(MotionPlaybackStep.RestoreStatic, motionPlaybackStep(false, true))
        assertEquals(MotionPlaybackStep.Wait, motionPlaybackStep(false, false))
        assertEquals(MotionPlaybackStep.Animate, motionPlaybackStep(true, false))
    }
}
