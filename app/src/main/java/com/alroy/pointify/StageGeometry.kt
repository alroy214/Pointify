package com.alroy.pointify

import kotlin.math.roundToInt

/** Natural content offsets, bounded by the scrollable viewport, never by synthetic padding. */
internal data class StageGeometry(
    val anchors: List<Int> = listOf(0, 0, 0, 0),
    val contentHeight: Int = 0,
    val viewportHeight: Int = 0
) {
    val ready: Boolean get() = contentHeight > 0 && viewportHeight > 0
    val maxScroll: Int get() = (contentHeight - viewportHeight).coerceAtLeast(0)

    // Preserve reachable section starts. Settings always targets the natural end.
    // If several starts are beyond the end on a large viewport, distribute only
    // those remaining navigation targets inside the remaining scroll distance.
    val targets: List<Int> get() {
        val end = maxScroll
        if (end == 0) return listOf(0, 0, 0, 0)
        val result = mutableListOf(0)
        for (i in 1..2) {
            val previous = result.last()
            val remaining = 3 - i
            val latest = (end - remaining).coerceAtLeast(previous)
            val desired = anchors[i]
            val target = if (desired <= latest) {
                desired.coerceAtLeast(previous)
            } else {
                previous + (end - previous) / (remaining + 1)
            }
            result.add(target.coerceIn(previous, latest))
        }
        result.add(end)
        return result
    }

    fun active(position: Int): Int {
        if (!ready || maxScroll == 0) return 0
        return targets.indexOfLast { it <= position }.coerceAtLeast(0)
    }

    // Exactly ten intermediate positions (1/11 through 10/11) per transition.
    fun step(position: Int): Int {
        val i = active(position)
        if (!ready || maxScroll == 0 || i == 3) return i * 11
        val points = targets
        val distance = (points[i + 1] - points[i]).coerceAtLeast(1)
        val fraction = (position - points[i]).toFloat() / distance
        return i * 11 + (fraction * 11).roundToInt().coerceIn(0, 10)
    }
    fun progress(position: Int): Float = step(position) / 11f

    companion object {
        fun fromSizes(sizes: List<Int>, spacing: Int, padding: Int, viewport: Int): StageGeometry {
            require(sizes.size == 4 && sizes.all { it >= 0 })
            val anchors = sizes.runningFold(0) { sum, size -> sum + size + spacing }.dropLast(1)
            return StageGeometry(anchors, sizes.sum() + 3 * spacing + 2 * padding, viewport)
        }
    }
}
