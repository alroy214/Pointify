package com.alroy.pointify

import kotlin.math.roundToInt

private const val STANDARD_STAGE_COUNT = 4
private const val COMMUNITY_STAGE_COUNT = 5
private const val TRANSITION_STEPS = 11
private const val INTERMEDIATE_STEPS = TRANSITION_STEPS - 1
private const val VERTICAL_PADDING_EDGES = 2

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
        if (end == 0) return List(anchors.size) { 0 }
        val lastStage = anchors.lastIndex
        val result = mutableListOf(0)
        for (i in 1 until lastStage) {
            val previous = result.last()
            val remaining = lastStage - i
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
        if (!ready || maxScroll == 0 || i == anchors.lastIndex) return i * TRANSITION_STEPS
        val points = targets
        val distance = (points[i + 1] - points[i]).coerceAtLeast(1)
        val fraction = (position - points[i]).toFloat() / distance
        return i * TRANSITION_STEPS +
            (fraction * TRANSITION_STEPS).roundToInt().coerceIn(0, INTERMEDIATE_STEPS)
    }
    fun progress(position: Int): Float = step(position).toFloat() / TRANSITION_STEPS

    companion object {
        fun fromSizes(sizes: List<Int>, spacing: Int, padding: Int, viewport: Int): StageGeometry {
            require(sizes.size in STANDARD_STAGE_COUNT..COMMUNITY_STAGE_COUNT)
            require(sizes.all { it >= 0 })
            val anchors = sizes.runningFold(0) { sum, size -> sum + size + spacing }.dropLast(1)
            val contentHeight =
                sizes.sum() + sizes.lastIndex * spacing + VERTICAL_PADDING_EDGES * padding
            return StageGeometry(anchors, contentHeight, viewport)
        }
    }
}
