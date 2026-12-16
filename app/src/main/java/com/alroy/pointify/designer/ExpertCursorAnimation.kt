package com.alroy.pointify.designer

import com.alroy.pointify.engine.CursorGif
import java.io.ByteArrayOutputStream
import kotlin.math.abs

/** An exportable GIF plus the separate hotspot metadata that GIF itself cannot represent. */
internal data class ExpertAnimatedCursor(val gif: ByteArray, val anchorX: Int, val anchorY: Int)

/** A style-preserving breathing pulse, not a model for animated body parts. */
internal object ExpertCursorAnimation {
    private const val MAX_SOURCE_EDGE = 512
    private const val MAX_GIF_EDGE = 96
    private const val MIN_EDGE = 2
    private const val FULL_PERCENT = 100
    private const val ALPHA_SHIFT = 24
    private const val MIN_OPAQUE = 128
    private val pulse = intArrayOf(100, 94, 86, 82, 86, 94)

    fun export(
        width: Int,
        height: Int,
        argb: IntArray,
        anchorX: Int,
        anchorY: Int
    ): ExpertAnimatedCursor {
        require(width in MIN_EDGE..MAX_SOURCE_EDGE && height in MIN_EDGE..MAX_SOURCE_EDGE)
        require(
            anchorX in 0 until width && anchorY in 0 until height && argb.size == width * height
        )
        val source = Raster(width, height, argb.copyOf(), anchorX, anchorY).fitForGif()
        val base =
            ByteArray(source.pixels.size) { GifPulseEncoder.index(source.pixels[it]).toByte() }
        require(base.any { it == 0.toByte() } && base.any { it != 0.toByte() }) {
            "An animated cursor needs a visible subject and a transparent background"
        }
        val frames = pulse.map { scale -> source.pulse(base, scale) }
        require(frames.any { !it.contentEquals(frames.first()) }) {
            "This subject is too small to visibly animate"
        }
        val gif = GifPulseEncoder.encode(source.width, source.height, frames)
        // Third party decoders can differ. Do not offer an export our native trial cannot re-import.
        CursorGif.decode(gif.inputStream())
        return ExpertAnimatedCursor(gif, source.anchorX, source.anchorY)
    }

    internal fun visible(argb: Int): Boolean = (argb ushr ALPHA_SHIFT) >= MIN_OPAQUE

    private data class Raster(
        val width: Int,
        val height: Int,
        val pixels: IntArray,
        val anchorX: Int,
        val anchorY: Int
    ) {
        fun fitForGif(): Raster {
            val largest = maxOf(width, height)
            if (largest <= MAX_GIF_EDGE) return this
            val w = (width * MAX_GIF_EDGE / largest).coerceAtLeast(MIN_EDGE)
            val h = (height * MAX_GIF_EDGE / largest).coerceAtLeast(MIN_EDGE)
            val x = project(anchorX, width, w)
            val y = project(anchorY, height, h)
            val resized = IntArray(w * h) { i ->
                val originalX = project(i % w, w, width)
                val originalY = project(i / w, h, height)
                pixels[originalY * width + originalX]
            }
            resized[y * w + x] = pixels[anchorY * width + anchorX]
            return Raster(w, h, resized, x, y)
        }

        private fun project(index: Int, from: Int, to: Int): Int =
            (index * (to - 1) + (from - 1) / 2) / (from - 1)

        fun pulse(base: ByteArray, scale: Int): ByteArray = ByteArray(base.size) { i ->
            val x = anchorX + inverse(i % width - anchorX, scale)
            val y = anchorY + inverse(i / width - anchorY, scale)
            if (x in 0 until width && y in 0 until height) base[y * width + x] else 0
        }

        private fun inverse(delta: Int, scale: Int): Int {
            val projected = (abs(delta) * FULL_PERCENT + scale / 2) / scale
            return if (delta < 0) -projected else projected
        }
    }
}

internal object GifPulseEncoder {
    private const val BYTE_BITS = 8
    private const val BYTE_MASK = 255
    private const val RED_SHIFT = 16
    private const val GREEN_BITS = 3
    private const val BLUE_BITS = 2
    private const val THREE_BIT_MASK = 7
    private const val TWO_BIT_MASK = 3
    private const val MAX_BLOCK_BYTES = 255
    private const val COLOR_TABLE_FLAGS = 0xf7
    private const val EXTENSION = 0x21
    private const val APPLICATION = 0xff
    private const val CONTROL = 0xf9
    private const val NETSCAPE_IDENTIFIER = "NETSCAPE2.0"
    private const val LOOP_SUBBLOCK_BYTES = 3
    private const val LOOP_FIELD_TYPE = 1
    private const val CONTROL_BYTES = 4
    private const val DISPOSE_BG_WITH_TRANSPARENCY = 9
    private const val IMAGE = 0x2c
    private const val TRAILER = 0x3b
    private const val DELAY_CENTISECONDS = 15
    private const val CLEAR = 256
    private const val END = 257
    private const val CODE_WIDTH = 9
    private const val LITERALS_PER_RESET = 240

    fun index(argb: Int): Int {
        if (!ExpertCursorAnimation.visible(argb)) return 0
        val r = (argb ushr RED_SHIFT and BYTE_MASK) ushr (BYTE_BITS - GREEN_BITS)
        val g = (argb ushr BYTE_BITS and BYTE_MASK) ushr (BYTE_BITS - GREEN_BITS)
        val b = (argb and BYTE_MASK) ushr (BYTE_BITS - BLUE_BITS)
        val rgb = (((r shl GREEN_BITS) or g) shl BLUE_BITS) or b
        return (rgb + 1).coerceAtMost(BYTE_MASK)
    }

    fun encode(
        width: Int,
        height: Int,
        frames: List<ByteArray>,
        exactPalette: IntArray? = null,
        delaysCs: IntArray? = null
    ): ByteArray = with(Wire()) {
        ascii("GIF89a")
        short(width)
        short(height)
        bytes(COLOR_TABLE_FLAGS, 0, 0)
        if (exactPalette == null) palette() else writeExactPalette(exactPalette)
        // Netscape repeat count 0 is infinite. No comments or identifying metadata.
        bytes(EXTENSION, APPLICATION, NETSCAPE_IDENTIFIER.length)
        ascii(NETSCAPE_IDENTIFIER)
        bytes(LOOP_SUBBLOCK_BYTES, LOOP_FIELD_TYPE, 0, 0, 0)
        frames.forEachIndexed { i, indices ->
            frame(width, height, indices, delaysCs?.get(i) ?: DELAY_CENTISECONDS)
        }
        bytes(TRAILER)
        result()
    }

    private fun Wire.palette() {
        bytes(0, 0, 0) // Index zero is only for transparency.
        for (index in 1..BYTE_MASK) {
            val value = if (index == BYTE_MASK) BYTE_MASK else index - 1
            val r = value ushr (GREEN_BITS + BLUE_BITS)
            val g = value ushr BLUE_BITS and THREE_BIT_MASK
            val b = value and TWO_BIT_MASK
            bytes(
                r * BYTE_MASK / THREE_BIT_MASK,
                g * BYTE_MASK / THREE_BIT_MASK,
                b * BYTE_MASK / TWO_BIT_MASK
            )
        }
    }

    private fun Wire.writeExactPalette(colors: IntArray) {
        require(colors.size <= MAX_BLOCK_BYTES)
        bytes(0, 0, 0)
        for (index in 0 until MAX_BLOCK_BYTES) {
            val rgb = colors.getOrElse(index) { 0 }
            bytes(rgb ushr RED_SHIFT, rgb ushr BYTE_BITS and BYTE_MASK, rgb and BYTE_MASK)
        }
    }

    private fun Wire.frame(width: Int, height: Int, indices: ByteArray, delayCs: Int) {
        bytes(EXTENSION, CONTROL, CONTROL_BYTES, DISPOSE_BG_WITH_TRANSPARENCY)
        short(delayCs)
        bytes(0, 0, IMAGE)
        short(0)
        short(0)
        short(width)
        short(height)
        bytes(0, BYTE_BITS)
        blocks(literalLzw(indices))
    }

    // Reset the dictionary before it reaches 10 bits. Decoder interoperability without unbounded
    // dictionaries or color stacks; fixed tiny frames comfortably fit the existing 256 KiB limit.
    private fun literalLzw(indices: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        fun code(value: Int) {
            buffer = buffer or (value shl bits)
            bits += CODE_WIDTH
            while (bits >= BYTE_BITS) {
                out.write(buffer and BYTE_MASK)
                buffer = buffer ushr BYTE_BITS
                bits -= BYTE_BITS
            }
        }
        indices.forEachIndexed { offset, value ->
            if (offset % LITERALS_PER_RESET == 0) code(CLEAR)
            code(value.toInt() and BYTE_MASK)
        }
        code(END)
        if (bits != 0) out.write(buffer)
        return out.toByteArray()
    }

    private class Wire {
        private val out = ByteArrayOutputStream()

        fun bytes(vararg values: Int) = values.forEach(out::write)
        fun ascii(value: String) = out.write(value.toByteArray(Charsets.US_ASCII))
        fun short(value: Int) = bytes(value and BYTE_MASK, value ushr BYTE_BITS)
        fun result(): ByteArray = out.toByteArray()

        fun blocks(data: ByteArray) {
            var offset = 0
            while (offset < data.size) {
                val count = minOf(MAX_BLOCK_BYTES, data.size - offset)
                bytes(count)
                out.write(data, offset, count)
                offset += count
            }
            bytes(0)
        }
    }
}
