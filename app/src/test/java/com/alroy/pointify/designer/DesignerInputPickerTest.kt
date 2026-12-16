package com.alroy.pointify.designer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesignerInputPickerTest {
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
}
