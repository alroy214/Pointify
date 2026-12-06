package com.alroy.pointify

import org.junit.Assert.*
import org.junit.Test

class StageGeometryTest {
    @Test fun measuredStagesUseExactAnchorsIncludingTallContent() {
        val g=StageGeometry.fromSizes(listOf(800,1200,800,800))
        assertEquals(listOf(0,800,2000,2800),g.anchors)
        assertTrue(g.ready)
        assertEquals(0,g.active(0))
        assertEquals(1,g.active(800))
        assertEquals(2,g.active(2000))
        assertEquals(3,g.active(2800))
        assertEquals(1.5f,g.progress(1400),0.001f)
        assertEquals(3f,g.progress(4000),0.001f)
    }

    @Test fun unknownLayoutHasNoPhantomStage() {
        assertFalse(StageGeometry().ready)
        assertEquals(0,StageGeometry().active(500))
        assertEquals(0f,StageGeometry().progress(500),0f)
    }
}
