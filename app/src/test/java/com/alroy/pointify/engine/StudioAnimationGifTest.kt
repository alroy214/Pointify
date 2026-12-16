package com.alroy.pointify.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioAnimationGifTest {
    @Test
    fun exportsDistinctTimedFramesAndPreservesTransparency() {
        val ink = 0xff336699.toInt()
        val left = intArrayOf(ink, 0, 0, 0)
        val right = intArrayOf(0, ink, 0, 0)
        val bytes = checkNotNull(encodeStudioAnimation(clip(left, right)))
        assertEquals("GIF89a", bytes.copyOfRange(0, 6).decodeToString())
        val decoded = CursorGif.decode(bytes.inputStream())
        assertEquals(2, decoded.width)
        assertEquals(2, decoded.height)
        assertTrue(bytes.decodeToString().contains("NETSCAPE2.0"))
        assertEquals(listOf(150L, 200L), decoded.frames.map { it.delayMs })
        assertArrayEquals(left, decoded.frames[0].pixels)
        assertArrayEquals(right, decoded.frames[1].pixels)
    }

    @Test
    fun doesNotExportIdenticalFrames() {
        val frame = intArrayOf(0xff336699.toInt(), 0, 0, 0)
        assertNull(encodeStudioAnimation(clip(frame, frame)))
    }

    private fun clip(first: IntArray, second: IntArray): CursorGif.Clip = CursorGif.Clip(
        2,
        2,
        listOf(CursorGif.Frame(first, 150), CursorGif.Frame(second, 200)),
        2,
        350,
        true
    )
}
