package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class StudioEngineAvailabilityTest {
    @Test
    fun previewOnlyOffersEnablerHelpForPotentiallyCompatibleDevices() {
        assertEquals(
            StudioEngineAvailability.PreviewEnablerHelp,
            StudioEngineAvailability.resolved(false, preview = true, mayUseEnabler = true)
        )
        assertEquals(
            StudioEngineAvailability.Unavailable,
            StudioEngineAvailability.resolved(false, preview = true)
        )
    }

    @Test
    fun stableHelpIsOptionalAndShownOnlyForPotentiallyCompatibleDevices() {
        assertEquals(
            StudioEngineAvailability.OptionalEnablerHelp,
            StudioEngineAvailability.resolved(false, mayUseEnabler = true)
        )
        assertEquals(StudioEngineAvailability.Unavailable, StudioEngineAvailability.resolved(false))
        assertEquals(
            StudioEngineAvailability.Available,
            StudioEngineAvailability.resolved(true, preview = true, mayUseEnabler = true)
        )
    }
}
