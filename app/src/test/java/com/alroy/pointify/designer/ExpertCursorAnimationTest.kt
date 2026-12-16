package com.alroy.pointify.designer

import com.alroy.pointify.engine.CursorGif
import com.alroy.pointify.engine.CursorGifTimeline
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertCursorAnimationTest {
    @Test
    fun rgbaPngKeepsHotspotAndTransparencyThroughNativeGifDecoder() {
        val source = fixture(48, 42)
        val artifact = ExpertCursorAnimation.export(
            source.width,
            source.height,
            source.pixels(),
            17,
            18
        )
        assertEquals(17, artifact.anchorX)
        assertEquals(18, artifact.anchorY)
        val clip = CursorGif.decode(artifact.gif.inputStream())
        assertEquals(48, clip.width)
        assertEquals(42, clip.height)
        val hotspot = 18 * clip.width + 17
        assertTrue(clip.frames.map { frame -> frame.pixels.count { it != 0 } }.distinct().size >= 3)
        assertTrue(clip.frames.all { it.delayMs == 150L && it.pixels[hotspot] == Color.RED.rgb })
        assertTrue(clip.frames.all { it.pixels.first() == 0 && it.pixels.last() == 0 })
        val timeline = CursorGifTimeline(clip, 1_000L)
        assertEquals(0, timeline.next(1_000L, 48))
        timeline.submitted(1_000L, 0, 48)
        assertEquals(1, timeline.next(1_150L, 48))
        timeline.submitted(1_150L, 1, 48)
        assertEquals(0, timeline.next(1_900L, 48))
    }

    @Test
    fun independentGifReaderVerifiesLoopAndSemantics() {
        val source = fixture(48, 42)
        val bytes = ExpertCursorAnimation.export(48, 42, source.pixels(), 17, 18).gif
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        try {
            ImageIO.createImageInputStream(bytes.inputStream()).use { stream ->
                reader.input = stream
                assertEquals(6, reader.getNumImages(true))
                repeat(6) { frameIndex ->
                    val frame = reader.read(frameIndex)
                    assertEquals(0, frame.getRGB(0, 0) ushr 24)
                    assertEquals(Color.RED.rgb, frame.getRGB(17, 18))
                    val root = reader.getImageMetadata(frameIndex)
                        .getAsTree("javax_imageio_gif_image_1.0")
                    val control = (0 until root.childNodes.length).map { root.childNodes.item(it) }
                        .first { it.nodeName == "GraphicControlExtension" }
                    assertEquals("15", control.attributes.getNamedItem("delayTime").nodeValue)
                    assertEquals(
                        "restoreToBackgroundColor",
                        control.attributes.getNamedItem("disposalMethod").nodeValue
                    )
                }
            }
        } finally {
            reader.dispose()
        }
        assertTrue(
            bytes.toString(
                Charsets.ISO_8859_1
            ).contains("NETSCAPE2.0\u0003\u0001\u0000\u0000\u0000")
        )
    }

    @Test
    fun deterministicExportFitsNativeBoundsForLargeCrop() {
        val source = fixture(512, 384)
        val pixels = source.pixels()
        val first = ExpertCursorAnimation.export(512, 384, pixels, 17, 18)
        val second = ExpertCursorAnimation.export(512, 384, pixels, 17, 18)
        assertArrayEquals(first.gif, second.gif)
        assertTrue(first.gif.size < 256 * 1024)
        val clip = CursorGif.decode(first.gif.inputStream())
        assertEquals(96, clip.width)
        assertEquals(72, clip.height)
        assertTrue(
            clip.frames.all {
                it.pixels[first.anchorY * clip.width + first.anchorX] ==
                    Color.RED.rgb
            }
        )
    }

    @Test
    fun rejectsOpaqueInvisibleInvalidAndUnchangingSources() {
        val onePixel = IntArray(24 * 24).also { it[12 * 24 + 12] = Color.RED.rgb }
        val empty = IntArray(24 * 24)
        val opaque = IntArray(24 * 24) { Color.RED.rgb }
        listOf(onePixel, empty, opaque, IntArray(14)).forEach { rejected ->
            assertTrue(
                runCatching {
                    ExpertCursorAnimation.export(24, 24, rejected, 12, 12)
                }.isFailure
            )
        }
        assertTrue(runCatching { ExpertCursorAnimation.export(24, 24, empty, 24, 12) }.isFailure)
    }

    private fun fixture(width: Int, height: Int): BufferedImage {
        val generated = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphic = generated.createGraphics()
        try {
            graphic.color = Color.BLUE
            graphic.fillRect(6, 7, width * 2 / 3, height * 2 / 3)
            graphic.color = Color.RED
            graphic.fillRect(12, 12, 12, 12)
        } finally {
            graphic.dispose()
        }
        val png = ByteArrayOutputStream().use {
            check(ImageIO.write(generated, "png", it))
            it.toByteArray()
        }
        return ImageIO.read(png.inputStream())
    }

    private fun BufferedImage.pixels() = getRGB(0, 0, width, height, null, 0, width)
}
