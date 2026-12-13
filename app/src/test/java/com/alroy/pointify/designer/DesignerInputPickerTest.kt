package com.alroy.pointify.designer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesignerInputPickerTest {
    @Test
    fun nanoIsDefaultOnlyWhenReadyInBothModes() {
        for (fallback in listOf(DesignerInput.GUIDED, DesignerInput.DIRECT)) {
            val options = listOf(DesignerInput.NANO, fallback)
            assertEquals(DesignerInput.NANO, selectDesignerInput(options, null, nanoReady = true))
            assertEquals(fallback, selectDesignerInput(options, null, nanoReady = false))
        }
    }

    @Test
    fun basicSelectsTextAndNeverDefaultsToManual() {
        val options = listOf(DesignerInput.NANO, DesignerInput.FREE_TEXT, DesignerInput.GUIDED)
        assertEquals(DesignerInput.NANO, selectBasicDesignerInput(options, null, nanoReady = true))
        assertEquals(
            DesignerInput.FREE_TEXT,
            selectBasicDesignerInput(options, null, nanoReady = false)
        )
        assertEquals(
            DesignerInput.GUIDED,
            selectBasicDesignerInput(options, DesignerInput.GUIDED, nanoReady = true)
        )
        assertNull(selectBasicDesignerInput(listOf(DesignerInput.GUIDED), null, nanoReady = false))
        assertNull(selectBasicDesignerInput(listOf(DesignerInput.NANO), null, nanoReady = false))
    }

    @Test
    fun explicitChoiceWinsUntilItIsUnavailable() {
        val options = listOf(DesignerInput.NANO, DesignerInput.DIRECT)
        assertEquals(
            DesignerInput.DIRECT,
            selectDesignerInput(options, DesignerInput.DIRECT, nanoReady = true)
        )
        assertEquals(
            DesignerInput.DIRECT,
            selectDesignerInput(listOf(DesignerInput.DIRECT), DesignerInput.NANO, nanoReady = false)
        )
        assertEquals(
            DesignerInput.NANO,
            selectDesignerInput(
                listOf(DesignerInput.NANO, DesignerInput.GUIDED),
                DesignerInput.NANO,
                false
            )
        )
        assertNull(selectDesignerInput(emptyList(), DesignerInput.DIRECT, nanoReady = false))
    }
}
