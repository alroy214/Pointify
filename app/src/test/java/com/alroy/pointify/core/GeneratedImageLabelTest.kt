package com.alroy.pointify.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GeneratedImageLabelTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun existingPrivateGeneratedMarkerStillLabelsAnImageAfterReopen() {
        val folder = files.newFolder()
        PointerImageOrigins(folder).write("existing", PointerImageSource.Generated)
        val reopened = PointerImageOrigins(folder)
        assertTrue(isGeneratedImageLabel(reopened.read("existing"), hasExpertReceipt = false))
        assertFalse(isGeneratedImageLabel(reopened.read("restored-copy"), hasExpertReceipt = false))
    }

    @Test
    fun importIsNotRelabeledAndReceiptStillWorksForLegacyUnmarkedExpertImage() {
        assertFalse(isGeneratedImageLabel(PointerImageSource.Imported, hasExpertReceipt = false))
        assertFalse(isGeneratedImageLabel(PointerImageSource.Imported, hasExpertReceipt = true))
        assertTrue(isGeneratedImageLabel(null, hasExpertReceipt = true))
    }
}
