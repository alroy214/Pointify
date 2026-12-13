package com.alroy.pointify.community.firebase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StarWriteChangeTest {
    @Test
    fun ownerVotesCountOnceAndCanBeRemovedWithoutAnExtraRead() {
        val added = starWriteChange("cursor", "owner", "owner", 0, false, true)
        assertEquals(1L, added.delta)
        assertEquals(1, added.result.rating)
        assertTrue(added.result.starred)

        val repeat = starWriteChange("cursor", "owner", "owner", 1, true, true)
        assertEquals(0L, repeat.delta)
        assertEquals(added.result, repeat.result)

        val removed = starWriteChange("cursor", "owner", "owner", 1, true, false)
        assertEquals(-1L, removed.delta)
        assertEquals(0, removed.result.rating)
        assertFalse(removed.result.starred)
    }
}
