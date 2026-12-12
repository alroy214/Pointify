package com.alroy.pointify.designer

import java.util.Locale
import java.util.Random
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias SpritePredictor = (FloatArray, Float) -> FloatArray

/** Direct RGBA flow matching following the pinned m-p1 model card, not an image library. */
internal object EmbeddedSpriteSampler {
    private const val SIDE = 16
    private const val PADDING = 1
    const val PADDED_SIDE = SIDE + PADDING * 2
    private const val AREA = SIDE * SIDE
    private const val RGB_CHANNELS = 3
    private const val RGBA_CHANNELS = 4
    private const val FLOATS = AREA * RGBA_CHANNELS
    private const val TOKENS = 12
    private const val FIRST_WORD_ID = 3
    private const val NO_CONDITION = 2L
    private const val STEPS = 16
    private const val T_STOP = 0.05f
    private const val GUIDANCE = 1.5f
    private const val TWO_BRANCHES = 2
    private const val CHANNEL_MASK = 255
    private const val HALF_CHANNEL = 127.5f
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val OPAQUE = 0xff000000.toInt()
    private const val MAX_ASCII = 127
    private val tokenPattern = Regex("[a-z0-9]+(?:[-'][a-z0-9]+)*")

    fun caption(description: String, vocabulary: Map<String, Int>): LongArray {
        val words = tokenPattern.findAll(description.lowercase(Locale.ROOT)).map {
            it.value
        }.toList()
        if (description.any { it.code > MAX_ASCII } || words.size !in 1..TOKENS) {
            throw UnsupportedExpertPrompt()
        }
        val ids = words.map { word ->
            vocabulary[word]?.takeIf { it >= FIRST_WORD_ID }?.toLong()
                ?: throw UnsupportedExpertPrompt()
        }
        return LongArray(TWO_BRANCHES * TOKENS).also { pair ->
            ids.forEachIndexed { index, id -> pair[index] = id }
            pair[TOKENS] = NO_CONDITION
        }
    }

    suspend fun sample(model: ByteArray, palette: ByteArray, prompt: LongArray): IntArray {
        val random = Random()
        val noise = FloatArray(FLOATS) { random.nextGaussian().toFloat() }
        return sampleWithNoise(model, palette, prompt, noise)
    }

    internal suspend fun sampleWithNoise(
        model: ByteArray,
        palette: ByteArray,
        prompt: LongArray,
        noise: FloatArray
    ): IntArray {
        require(noise.size == FLOATS && prompt.size == TWO_BRANCHES * TOKENS)
        val output = withSpritePredictor(model, prompt) { predict -> evolve(predict, noise) }
        currentCoroutineContext().ensureActive()
        return pixels(output, palette)
    }

    private suspend fun evolve(predict: SpritePredictor, noise: FloatArray): FloatArray {
        val z = noise.copyOf()
        repeat(STEPS) { step ->
            currentCoroutineContext().ensureActive()
            val t = timeAt(step)
            val ratio = timeAt(step + 1) / t
            update(z, predict(z, t), ratio)
        }
        return z
    }

    private const val LAST_GRID_INDEX = STEPS - 1
    private fun timeAt(index: Int): Float =
        if (index == STEPS) 0f else 1f - (1f - T_STOP) * index / LAST_GRID_INDEX

    private fun update(z: FloatArray, predict: FloatArray, ratio: Float) {
        for (i in z.indices) {
            val base = predict[i + FLOATS]
            val estimate = base + GUIDANCE * (predict[i] - base)
            z[i] = ratio * z[i] + (1f - ratio) * estimate
            check(z[i].isFinite())
        }
    }

    private fun pixels(z: FloatArray, palette: ByteArray): IntArray {
        val result = IntArray(PADDED_SIDE * PADDED_SIDE)
        for (i in 0 until AREA) {
            if (z[RGB_CHANNELS * AREA + i] >= 0f) {
                val color = closestColor(z, i, palette)
                val x = i % SIDE + PADDING
                val y = i / SIDE + PADDING
                result[y * PADDED_SIDE + x] = color
            }
        }
        return result
    }

    private fun closestColor(z: FloatArray, i: Int, palette: ByteArray): Int {
        var score = Float.POSITIVE_INFINITY
        var position = RGB_CHANNELS
        for (from in RGB_CHANNELS until palette.size step RGB_CHANNELS) {
            var distance = 0f
            repeat(RGB_CHANNELS) { channel ->
                val candidate = component(palette, from + channel) / HALF_CHANNEL - 1f
                val delta = candidate - z[channel * AREA + i]
                distance += delta * delta
            }
            if (distance < score) {
                score = distance
                position = from
            }
        }
        return OPAQUE or (component(palette, position) shl RED_SHIFT) or
            (component(palette, position + 1) shl GREEN_SHIFT) or component(palette, position + 2)
    }

    private fun component(palette: ByteArray, at: Int): Int = palette[at].toInt() and CHANNEL_MASK
}
