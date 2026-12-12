package com.alroy.pointify

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayDiagnosticsClipboardTest {
    @Test
    fun copyStatusSaysCopiedOnlyWhenClipboardAcceptsTheReport() {
        assertEquals(R.string.status_diagnostics_copied, displayDiagnosticsCopyStatus { true })
        assertEquals(
            R.string.status_diagnostics_copy_failed,
            displayDiagnosticsCopyStatus {
                false
            }
        )
        assertEquals(
            R.string.status_diagnostics_copy_failed,
            displayDiagnosticsCopyStatus { throw SecurityException("Clipboard unavailable") }
        )
    }
}
