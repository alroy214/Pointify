package com.alroy.pointify.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorGifTest {
    private fun fixture(disposal: Int): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/cursor-gif/test$disposal.gif"))
            .use { it.readBytes() }

    @Test
    fun readsTransparencyAndCompositedDisposal() {
        for (disposal in 2..3) {
            val clip = CursorGif.decode(fixture(disposal).inputStream())
            assertEquals(24, clip.width)
            assertEquals(22, clip.height)
            assertEquals(listOf(130L, 150L, 250L), clip.frames.map { it.delayMs })
            val colors = clip.frames.map { f ->
                assertEquals(64, f.pixels.count { it != 0 })
                f.pixels.filter { it != 0 }.distinct().single()
            }
            assertEquals(listOf(0xffff0000.toInt(), 0xff008000.toInt(), 0xff0000ff.toInt()), colors)
        }
    }

    @Test
    fun capsSubmissionsAndSkipsAheadWithoutChangingGifTime() {
        val timeline = CursorGifTimeline(CursorGif.decode(fixture(2).inputStream()), 1_000L)
        assertEquals(0, timeline.next(1_000L, 30))
        timeline.submitted(1_000L, 0, 30)
        assertNull(timeline.next(1_124L, 42))
        assertEquals(0, timeline.next(1_125L, 42))
        assertEquals(2, timeline.next(1_300L, 30))
        timeline.submitted(1_300L, 2, 30)
        assertNull(timeline.next(1_429L, 30))
        assertEquals(0, timeline.next(1_530L, 30))
    }

    @Test
    fun rejectsTruncatedAndOversizeInput() {
        val bytes = fixture(3)
        val tooWide = bytes.copyOf().also { it[6] = 129.toByte() }
        listOf(bytes.copyOf(bytes.size - 1), tooWide, ByteArray(262_145)).forEach { malformed ->
            assertTrue(runCatching { CursorGif.decode(malformed.inputStream()) }.isFailure)
        }
    }
}
