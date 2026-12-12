package com.alroy.pointify

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.dp

/** Keeps chip artwork, labels and order, using their measured widths at the current font scale. */
@Composable
internal fun BalancedShapeChips(content: @Composable () -> Unit) {
    Layout(content = content, modifier = Modifier) { measurables, constraints ->
        val gap = 8.dp.roundToPx()
        val chips = measurables.map {
            it.measure(constraints.copy(minWidth = 0, minHeight = 0))
        }
        val rows = balancedChipRows(chips.map { it.width }, constraints.maxWidth, gap)
        val width = rows.maxOfOrNull { row ->
            row.sumOf { chips[it].width } + (row.count() - 1) * gap
        } ?: 0
        val height = rows.sumOf { row -> row.maxOf { chips[it].height } }
        layout(
            width.coerceIn(constraints.minWidth, constraints.maxWidth),
            height.coerceIn(constraints.minHeight, constraints.maxHeight)
        ) {
            var y = 0
            for (row in rows) {
                var x = 0
                for (index in row) {
                    val chip = chips[index]
                    chip.placeRelative(x, y)
                    x += chip.width + gap
                }
                y += row.maxOf { chips[it].height }
            }
        }
    }
}

private data class ChipRows(val ranges: List<IntRange>, val singles: Int, val raggedness: Double)

internal fun balancedChipRows(widths: List<Int>, available: Int, gap: Int): List<IntRange> {
    val best = arrayOfNulls<ChipRows>(widths.size + 1)
    best[widths.size] = ChipRows(emptyList(), 0, 0.0)
    val ranking = compareBy<ChipRows>({ it.singles }, { it.ranges.size }, { it.raggedness })
    for (first in widths.indices.reversed()) {
        var occupied = 0L
        for (last in first until widths.size) {
            occupied += widths[last] + if (last == first) 0L else gap.toLong()
            if (occupied > available && last != first) break
            val following = requireNotNull(best[last + 1])
            val slack = (available - occupied).coerceAtLeast(0).toDouble()
            val candidate = ChipRows(
                listOf(first..last) + following.ranges,
                (if (first == last) 1 else 0) + following.singles,
                slack * slack + following.raggedness
            )
            val current = best[first]
            if (current == null || ranking.compare(candidate, current) < 0) best[first] = candidate
        }
    }
    return requireNotNull(best[0]).ranges
}
