package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class StudioEngineAvailabilityTest {
    @Test
    fun previewHelpExplicitlyDoesNotPromiseEnablerSupport() {
        assertEquals(
            StudioEngineAvailability.PreviewWithoutEnabler,
            StudioEngineAvailability.resolved(false, preview = true, mayUseEnabler = true)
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
