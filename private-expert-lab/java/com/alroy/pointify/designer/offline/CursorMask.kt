package com.alroy.pointify.designer.offline

import kotlin.math.roundToInt

internal object CursorMask {
    const val SIDE = 320
    const val AREA = SIDE * SIDE
    const val CHANNELS = 3
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val ALPHA_SHIFT = 24
    private const val CHANNEL_MAX = 255
    private const val RGB_ONLY = 0x00ffffff
    private const val MIN_RANGE = 0.40f
    private const val ALPHA_LOW = 0.12f
    private const val ALPHA_SPAN = 0.76f
    private const val COVERAGE_DIVISOR = 100
    private val shifts = intArrayOf(RED_SHIFT, GREEN_SHIFT, 0)
    private val means = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val deviations = floatArrayOf(0.229f, 0.224f, 0.225f)

    fun modelInput(rgb: IntArray): FloatArray? {
        if (rgb.size != AREA) return null
        val max = rgb.maxOf { pixel -> shifts.maxOf { extract(pixel, it) } }
        return max.takeIf { it != 0 }?.let {
            FloatArray(CHANNELS * AREA) { index ->
                val channel = index / AREA
                val component = extract(rgb[index % AREA], shifts[channel])
                (component.toFloat() / max - means[channel]) / deviations[channel]
            }
        }
    }

    private fun extract(pixel: Int, shift: Int) = (pixel ushr shift) and CHANNEL_MAX

    fun apply(rgb: IntArray, mask: FloatArray): IntArray? {
        if (rgb.size != AREA || !valid(mask)) return null
        val result = IntArray(AREA)
        var clear = 0
        var opaque = 0
        for (i in result.indices) {
            val alpha = (
                ((mask[i] - ALPHA_LOW) / ALPHA_SPAN).coerceIn(
                    0f,
                    1f
                ) * CHANNEL_MAX
                ).roundToInt()
            if (alpha == 0) clear++
            if (alpha == CHANNEL_MAX) opaque++
            result[i] = if (alpha == 0) 0 else (alpha shl ALPHA_SHIFT) or (rgb[i] and RGB_ONLY)
        }
        val minimum = AREA / COVERAGE_DIVISOR
        return result.takeIf { clear >= minimum && opaque >= minimum }
    }

    private fun valid(values: FloatArray): Boolean = values.size == AREA &&
        values.all { it.isFinite() && it in 0f..1f } &&
        values.max() - values.min() >= MIN_RANGE
}
