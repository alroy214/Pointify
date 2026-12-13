package com.alroy.pointify.designer

import com.alroy.pointify.engine.CursorGif

internal const val EXPERT_FLAME_SIDE = 18
private const val FRAME_COUNT = 6
private const val CHANNELS = 4
private const val ALPHA_CHANNEL = 3
private const val ALPHA_SHIFT = 24
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val RGB_MASK = 0xffffff
private const val BYTE_MASK = 0xff
private const val PALETTE_LIMIT = 255
private const val MS_PER_CS = 10
private const val PIXELS = EXPERT_FLAME_SIDE * EXPERT_FLAME_SIDE
private const val FRAME_BYTES = PIXELS * CHANNELS
private const val NATIVE_SAFE_SLOWDOWN = 2
private val nativeDelaysCs = intArrayOf(11, 8, 10, 12, 8, 10)

// Preserve relative phase timing while respecting CursorGif's eight-submissions-per-second cap.
private val playbackDelaysCs =
    IntArray(FRAME_COUNT) { nativeDelaysCs[it] * NATIVE_SAFE_SLOWDOWN }

/** Present only on a draft issued by the verified native Expert model. */
internal fun interface ExpertFlameMotion {
    fun timeline(source: ByteArray, hotspotX: Int, hotspotY: Int): ByteArray?
}

@Suppress("ReturnCount") // Unsupported raster/packet/encoder states are explicit fail-closed exits.
internal fun ExpertFlameMotion.encode(
    source: IntArray,
    hotspotX: Int,
    hotspotY: Int
): ExpertAnimatedCursor? {
    if (source.size != PIXELS || hotspotX !in 1 until EXPERT_FLAME_SIDE - 1 ||
        hotspotY !in 1 until EXPERT_FLAME_SIDE - 1
    ) {
        return null
    }
    val packet = timeline(toRgba(source), hotspotX, hotspotY) ?: return null
    val frames = decodeTimeline(packet) ?: return null
    val anchor = hotspotY * EXPERT_FLAME_SIDE + hotspotX
    if (!frames.first().contentEquals(source) || frames.any { it[anchor] != source[anchor] } ||
        frames.all { it.contentEquals(source) }
    ) {
        return null
    }
    val palette = frames.flatMap { it.asIterable() }.asSequence()
        .filter { it ushr ALPHA_SHIFT != 0 }.map { it and RGB_MASK }.distinct().sorted().toList()
    if (palette.isEmpty() || palette.size > PALETTE_LIMIT) return null
    val byColor = palette.withIndex().associate { (index, rgb) -> rgb to index + 1 }
    val indexed = frames.map { pixels ->
        ByteArray(PIXELS) { i ->
            val pixel = pixels[i]
            if (pixel ushr ALPHA_SHIFT == 0) 0 else byColor.getValue(pixel and RGB_MASK).toByte()
        }
    }
    val gif = GifPulseEncoder.encode(
        EXPERT_FLAME_SIDE,
        EXPERT_FLAME_SIDE,
        indexed,
        palette.toIntArray(),
        playbackDelaysCs
    )
    val clip = CursorGif.decode(gif.inputStream())
    if (!matchesExactTimeline(clip, frames)) return null
    return ExpertAnimatedCursor(gif, hotspotX, hotspotY)
}

private fun matchesExactTimeline(clip: CursorGif.Clip, frames: List<IntArray>): Boolean =
    clip.frames.size == FRAME_COUNT && clip.frames.withIndex().all { (index, frame) ->
        frame.delayMs == (playbackDelaysCs[index] * MS_PER_CS).toLong() &&
            frame.pixels.indices.all { i ->
                val expected = frames[index][i]
                if (expected ushr ALPHA_SHIFT == 0) {
                    frame.pixels[i] ushr ALPHA_SHIFT == 0
                } else {
                    frame.pixels[i] == expected
                }
            }
    }

@Suppress("ReturnCount") // An invalid header or pixel aborts without a partial timeline.
private fun decodeTimeline(packet: ByteArray): List<IntArray>? {
    if (packet.size != FRAME_COUNT + FRAME_COUNT * FRAME_BYTES ||
        nativeDelaysCs.indices.any { packet[it].toInt() != nativeDelaysCs[it] }
    ) {
        return null
    }
    return List(FRAME_COUNT) { f ->
        IntArray(PIXELS) { i ->
            val p = FRAME_COUNT + f * FRAME_BYTES + i * CHANNELS
            val alpha = packet[p + ALPHA_CHANNEL].toInt() and BYTE_MASK
            if (alpha != 0 && alpha != BYTE_MASK) return null
            (alpha shl ALPHA_SHIFT) or
                ((packet[p].toInt() and BYTE_MASK) shl RED_SHIFT) or
                ((packet[p + 1].toInt() and BYTE_MASK) shl GREEN_SHIFT) or
                (packet[p + 2].toInt() and BYTE_MASK)
        }
    }
}

private fun toRgba(source: IntArray): ByteArray = ByteArray(FRAME_BYTES).also { bytes ->
    source.forEachIndexed { index, pixel ->
        val to = index * CHANNELS
        bytes[to] = (pixel ushr RED_SHIFT).toByte()
        bytes[to + 1] = (pixel ushr GREEN_SHIFT).toByte()
        bytes[to + 2] = pixel.toByte()
        bytes[to + ALPHA_CHANNEL] = (pixel ushr ALPHA_SHIFT).toByte()
    }
}
