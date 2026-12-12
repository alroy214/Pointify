package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BalancedShapeChipsTest {
    @Test
    fun avoidsLoneFinalChipWithoutChangingOrder() {
        assertEquals(listOf(0..1, 2..3), balancedChipRows(List(4) { 45 }, 150, 5))
    }

    @Test
    fun allowsSingleChipOnlyWhenTheWidthsRequireIt() {
        assertEquals(listOf(0..0, 1..1, 2..2), balancedChipRows(List(3) { 70 }, 100, 5))
    }

    @Test
    fun preservesAllChipsAndFitsWideAndNarrowAvailableSpace() {
        val widths = listOf(84, 92, 88, 71, 65, 45, 74, 51, 61, 80, 95)
        for (available in listOf(260, 390, 620)) {
            val rows = balancedChipRows(widths, available, 8)
            assertEquals(widths.indices.toList(), rows.flatMap { it.toList() })
            assertTrue(
                rows.all { row ->
                    row.sumOf { widths[it] } + (row.count() - 1) * 8 <=
                        available
                }
            )
            assertTrue(rows.all { it.count() > 1 })
        }
    }
}
