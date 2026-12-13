package com.alroy.pointify.designer

import com.alroy.pointify.engine.CursorGif
import java.security.MessageDigest
import java.util.Base64
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExpertFlameMotionTest {
    @Test
    fun realNativeFixtureKeepsExactColorsHotspotAndSafePlaybackTiming() {
        val (source, packet) = fixture()
        var routedHotspot: Pair<Int, Int>? = null
        val motion = ExpertFlameMotion { rgba, x, y ->
            assertEquals(source.size * 4, rgba.size)
            routedHotspot = x to y
            packet
        }
        val art = requireNotNull(motion.encode(source, 9, 9))
        val clip = CursorGif.decode(art.gif.inputStream())
        assertEquals(9 to 9, routedHotspot)
        assertEquals(9, art.anchorX)
        assertEquals(9, art.anchorY)
        assertEquals(listOf(220L, 160L, 200L, 240L, 160L, 200L), clip.frames.map { it.delayMs })
        assertArrayEquals(source, clip.frames.first().pixels)
        assertEquals(6, clip.encodedFrameCount)
        assertEquals(1180L, clip.encodedCycleMs)
    }

    @Test
    fun unavailableOrWrongTimingNeverFallsBackToPulseOrChangesPixels() {
        val (source, packet) = fixture()
        val before = source.copyOf()
        assertNull(ExpertFlameMotion { _, _, _ -> null }.encode(source, 9, 9))
        val corrupted = packet.copyOf().apply { this[1] = 15 }
        assertNull(ExpertFlameMotion { _, _, _ -> corrupted }.encode(source, 9, 9))
        assertArrayEquals(before, source)
    }

    private fun fixture(): Pair<IntArray, ByteArray> {
        val lines = requireNotNull(javaClass.getResourceAsStream("/expert-fire13-golden.txt"))
            .bufferedReader().use { it.readLines() }
        val png = Base64.getDecoder().decode(lines[1])
        val packet = Base64.getDecoder().decode(lines[3])
        assertEquals(lines[0], digest(png))
        assertEquals(lines[2], digest(packet))
        val image = ImageIO.read(png.inputStream())
        return image.getRGB(0, 0, image.width, image.height, null, 0, image.width) to packet
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
}
