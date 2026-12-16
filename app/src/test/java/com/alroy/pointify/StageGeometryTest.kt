package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StageGeometryTest {
    @Test fun naturalContentHasNoSyntheticSpaceAndSettingsTargetsEnd() {
        val g = StageGeometry.fromSizes(listOf(400, 800, 500, 250), 20, 18, 700)
        assertEquals(listOf(0, 420, 1240, 1760), g.anchors)
        assertEquals(2046, g.contentHeight)
        assertEquals(1346, g.maxScroll)
        assertEquals(listOf(0, 420, 1240, 1346), g.targets)
        assertEquals(3, g.active(g.maxScroll))
        assertEquals(3f, g.progress(g.maxScroll), 0f)
    }

    @Test fun exactlyTenInteriorPositionsInEachTransition() {
        val g = StageGeometry.fromSizes(listOf(1100, 1100, 1100, 1100), 0, 0, 1100)
        for (stage in 0..2) {
            val steps = (0..11).map { g.step(stage * 1100 + it * 100) }
            assertEquals((stage * 11..(stage + 1) * 11).toList(), steps)
            assertEquals(10, steps.drop(1).dropLast(1).size)
        }
    }

    @Test fun largeViewportKeepsTargetsReachableWithoutAddingHeight() {
        val g = StageGeometry.fromSizes(listOf(400, 500, 300, 200), 20, 18, 1000)
        assertEquals(1496, g.contentHeight)
        assertEquals(496, g.maxScroll)
        assertTrue(g.targets.zipWithNext().all { (a, b) -> b > a })
        assertEquals(496, g.targets.last())
        assertEquals(33, g.step(496))
    }

    @Test fun optionalProfileIsReachableAfterSettingsWithoutSyntheticSpace() {
        val g = StageGeometry.fromSizes(listOf(400, 800, 500, 430, 600, 700), 20, 18, 700)
        assertEquals(listOf(0, 420, 1240, 1760, 2210, 2830), g.anchors)
        assertEquals(3566, g.contentHeight)
        assertEquals(2866, g.maxScroll)
        assertEquals(1760, g.targets[3])
        assertEquals(3, g.active(1760))
        assertEquals(4, g.active(2210))
        assertEquals(5, g.active(g.maxScroll))
        assertEquals(5f, g.progress(g.maxScroll), 0f)
    }

    @Test fun contentThatFitsHasZeroScrollExtent() {
        val g = StageGeometry.fromSizes(listOf(100, 100, 100, 100), 20, 18, 800)
        assertEquals(0, g.maxScroll)
        assertEquals(0, g.step(0))
        assertFalse(StageGeometry().ready)
    }
}
