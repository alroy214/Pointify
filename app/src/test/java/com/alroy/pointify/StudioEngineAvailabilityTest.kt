package com.alroy.pointify

import com.alroy.pointify.engine.EnablerStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class StudioEngineAvailabilityTest {
    @Test
    fun enablerHelpDoesNotClaimItCanFixUnknownOrActiveBackends() {
        val absent = EnablerStatus.Snapshot(installed = false, supported = false, active = false)
        val inactive = EnablerStatus.Snapshot(installed = true, supported = true, active = false)
        val unconfirmed = EnablerStatus.Snapshot(
            installed = true,
            supported = false,
            active = false
        )
        val active = EnablerStatus.Snapshot(installed = true, supported = true, active = true)

        assertEquals(
            StudioEngineAvailability.EnablerRequired,
            StudioEngineAvailability.resolved(false, absent)
        )
        assertEquals(
            StudioEngineAvailability.EnablerRequired,
            StudioEngineAvailability.resolved(false, inactive)
        )
        assertEquals(
            StudioEngineAvailability.Unavailable,
            StudioEngineAvailability.resolved(false, unconfirmed)
        )
        assertEquals(
            StudioEngineAvailability.Unavailable,
            StudioEngineAvailability.resolved(false, active)
        )
        assertEquals(StudioEngineAvailability.Unavailable, StudioEngineAvailability.resolved(false))
        assertEquals(
            StudioEngineAvailability.Available,
            StudioEngineAvailability.resolved(true, absent)
        )
    }
}
