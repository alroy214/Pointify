package com.alroy.pointify.engine

import com.alroy.pointify.designer.ExpertCursorAnimation
import com.alroy.pointify.designer.GifPulseEncoder

private const val MAX_EXACT_COLORS = 255
private const val RGB_MASK = 0xffffff
private const val MS_PER_CENTISECOND = 10L
private const val MAX_DELAY_CS = 65535L

/** Encode the same timed frames used by native animation, with GIF's one-bit alpha. */
internal fun encodeStudioAnimation(clip: CursorGif.Clip): ByteArray? {
    val colors = collectPalette(clip)
    val indexed = clip.frames.map { frame -> indexFrame(frame.pixels, colors) }
    val first = indexed.firstOrNull() ?: return null
    return if (indexed.any { !it.contentEquals(first) }) {
        val delays = clip.frames.map { frame ->
            (frame.delayMs / MS_PER_CENTISECOND).coerceIn(1, MAX_DELAY_CS).toInt()
        }.toIntArray()
        val palette = colors?.let { intArrayOf(0) + it.keys.toIntArray() }
        GifPulseEncoder.encode(clip.width, clip.height, indexed, palette, delays)
    } else {
        null
    }
}

private fun collectPalette(clip: CursorGif.Clip): Map<Int, Int>? {
    val colors = linkedMapOf<Int, Int>()
    for (frame in clip.frames) {
        for (argb in frame.pixels) {
            if (ExpertCursorAnimation.visible(argb)) {
                colors.getOrPut(argb and RGB_MASK) { colors.size + 1 }
                if (colors.size > MAX_EXACT_COLORS) return null
            }
        }
    }
    return colors
}

private fun indexFrame(pixels: IntArray, colors: Map<Int, Int>?): ByteArray =
    ByteArray(pixels.size) { i ->
        val argb = pixels[i]
        when {
            !ExpertCursorAnimation.visible(argb) -> 0
            colors == null -> GifPulseEncoder.index(argb)
            else -> colors.getValue(argb and RGB_MASK)
        }.toByte()
    }
