package com.alroy.pointify.community.firebase

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewRegularReceiptConfigTest {
    private fun preview(options: JSONObject) =
        PreviewRegularReceiptConfig.fromPackagedOptions(FirebaseEnvironment.PREVIEW, options)

    @Test
    fun noFlagsExpertFlagsOrStringFlagsDoNotActivateRegularHide() {
        val fixtures = listOf(
            JSONObject(),
            JSONObject("""{"enableExpertMedia":true,"enableExpertRecipeQueue":true}"""),
            JSONObject("""{"enableRegularPublicationReceipts":"true","enableRegularHideReceipts":true}"""),
            JSONObject("""{"enableRegularPublicationReceipts":true,"enableRegularHideReceipts":"true"}"""),
        )
        for (flags in fixtures) assertFalse(preview(flags).hideReceiptsEnabled)
    }

    @Test
    fun hideOptInNeedsPublishButDoesNotNeedExpertOrFinalization() {
        val hideOnly = JSONObject("""{"enableRegularHideReceipts":true}""")
        assertFalse(preview(hideOnly).publicationReceiptsEnabled)
        assertFalse(preview(hideOnly).hideReceiptsEnabled)
        val both = hideOnly.put("enableRegularPublicationReceipts", true)
        val config = preview(both)
        assertTrue(config.publicationReceiptsEnabled)
        assertTrue(config.hideReceiptsEnabled)
        assertTrue(shouldUseRegularHideReceipt(true, config.publicationReceiptsEnabled, config.hideReceiptsEnabled))
        val fixture = regularHidePublicationWrites("synthetic_1", "a".repeat(64), "published-stamp", "hide-stamp")
        assertEquals("hidden", fixture.marker["status"])
        assertEquals("hide", fixture.receipt["action"])
        assertEquals("published-stamp", fixture.receipt["publishedAt"])
    }

    @Test
    fun optInsCannotChangeStableAndPublishAloneDoesNotChangeHide() {
        val publication = JSONObject("""{"enableRegularPublicationReceipts":true}""")
        assertTrue(preview(publication).publicationReceiptsEnabled)
        assertFalse(preview(publication).hideReceiptsEnabled)
        val both = publication.put("enableRegularHideReceipts", true)
        val stable = PreviewRegularReceiptConfig.fromPackagedOptions(FirebaseEnvironment.PRODUCTION, both)
        assertFalse(stable.publicationReceiptsEnabled)
        assertFalse(stable.hideReceiptsEnabled)
        assertFalse(shouldUseRegularHideReceipt(false, true, true))
    }
}
