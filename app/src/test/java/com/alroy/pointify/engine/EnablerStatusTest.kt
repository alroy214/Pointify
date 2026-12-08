package com.alroy.pointify.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class EnablerStatusTest {
    @Test
    fun defaultsFailClosed() {
        assertFalse(EnablerStatus.isActive())
        assertFalse(EnablerStatus.isSupported())
    }

    @Test
    fun missingCompanionCannotBeActive() {
        assertEquals(
            EnablerStatus.Snapshot(false, false, false),
            EnablerStatus.snapshot(false, true, true)
        )
    }

    @Test
    fun installedAloneCannotBeActive() {
        assertEquals(
            EnablerStatus.Snapshot(true, false, false),
            EnablerStatus.snapshot(true, false, true)
        )
    }

    @Test
    fun onlyVerifiedCapabilityIsActive() {
        assertEquals(
            EnablerStatus.Snapshot(true, true, true),
            EnablerStatus.snapshot(true, true, true)
        )
    }
}
