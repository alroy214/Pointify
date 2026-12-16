package com.alroy.pointify.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplaySizeHandoffTest {
    @Test
    fun tabletToDexAndBackUsesDistinctSizesAndSkipsUnstableSamples() {
        val handoff = DisplaySizeHandoff(mapOf(0 to 42, 13 to 18))
        assertEquals(42, handoff.next(0, 1))
        handoff.submitted(42, 1)
        assertNull(handoff.next(0, 1))

        assertNull(handoff.next(13, 1))
        assertNull(handoff.next(-1, 1))
        assertNull(handoff.next(13, 1))
        assertEquals(18, handoff.next(13, 1))
        handoff.submitted(18, 1)

        assertNull(handoff.next(0, 1))
        assertEquals(42, handoff.next(0, 1))
    }

    @Test
    fun previewRollbackInvalidatesCachedSubmission() {
        val handoff = DisplaySizeHandoff(mapOf(0 to 42, 9 to 18))
        handoff.submitted(18, 2)
        assertNull(handoff.next(9, 2))
        assertEquals(18, handoff.next(9, 3))
    }

    @Test
    fun retryAfterBusyNativeRequestAndIgnoreObsoleteDisplayId() {
        val handoff = DisplaySizeHandoff(mapOf(0 to 42, 13 to 18))
        assertNull(handoff.next(9, 5))
        assertEquals(18, handoff.next(13, 5))
        assertEquals(18, handoff.next(13, 5))
    }
}
