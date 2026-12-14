package com.alroy.pointify.designer

import com.alroy.pointify.engine.CursorGif
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkedMotionThreeColorGifTest {
    @Test
    fun roundTripsThreeOpaqueColorsAndKeepsHotspotStill() {
        val result = linkedOutline(RECIPE) as LinkedMotionResult.Ready
        val cursor = result.cursor
        val clip = CursorGif.decode(cursor.gif.inputStream())
        assertTrue(clip.exactTiming)
        assertEquals(FRAME_COUNT, clip.frames.size)
        assertEquals(HOTSPOT, cursor.anchorX)
        assertEquals(HOTSPOT, cursor.anchorY)
        val anchor = cursor.anchorY * clip.width + cursor.anchorX
        for (frame in clip.frames) {
            assertEquals(BASE, frame.pixels[anchor])
            assertEquals(setOf(TRANSPARENT, BASE, SWING, FLICKER), frame.pixels.toSet())
        }
        assertTrue(clip.frames.map { it.pixels.toList() }.distinct().size >= MIN_POSES)
        for (moving in listOf(SWING, FLICKER)) {
            val poses = clip.frames.map { frame -> frame.pixels.map { it == moving } }
            assertTrue(poses.distinct().size >= MIN_POSES)
        }
    }

    private companion object {
        const val FRAME_COUNT = 8
        const val HOTSPOT = 9
        const val MIN_POSES = 3
        const val TRANSPARENT = 0
        val BASE = 0xff3d83ed.toInt()
        val SWING = 0xffee9740.toInt()
        val FLICKER = 0xfffb82a3.toInt()
        const val RECIPE = """linked-v2
base #3d83ed 7,7 11,7 11,12 7,12
part swing 0 6,9 #ee9740 3,8 6,8 6,10 3,10
part flicker 2 9,13 #fb82a3 8,13 10,13 11,16 7,16
hotspot 9,9"""
    }
}
