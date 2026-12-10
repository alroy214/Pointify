package com.alroy.pointify

import android.view.Display
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayReferenceTest {
    private fun reference(id: Int, flags: Int = 0, state: Int = Display.STATE_ON) =
        DisplaySpec(id, "Display", 1f, flags, state)

    @Test fun primaryAndCurrentRemainAvailable() {
        assertTrue(isDisplayReference(reference(0), 0))
        assertTrue(isDisplayReference(reference(3, Display.FLAG_PRIVATE), 3))
    }

    @Test fun onlyActivePublicPresentationDisplaysAreAlternateCandidates() {
        assertTrue(isDisplayReference(reference(2, Display.FLAG_PRESENTATION), 0))
        assertFalse(isDisplayReference(reference(2), 0))
        assertFalse(
            isDisplayReference(
                reference(2, Display.FLAG_PRIVATE or Display.FLAG_PRESENTATION),
                0
            )
        )
        assertFalse(
            isDisplayReference(reference(2, Display.FLAG_PRESENTATION, Display.STATE_OFF), 0)
        )
    }
}
