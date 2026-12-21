package com.alroy.pointify.community.firebase

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegularFinalizeWakeReceiptTest {
    @Test fun legacyReadyPendingOrExtraFieldsNeverClearReceipt() {
        for (value in listOf(
            """{"status":"ready"}""",
            """{"status":"ready","delivery":"pending"}""",
            """{"status":"ready","delivery":"accepted","published":true}""",
            """{"status":"published","delivery":"accepted"}""",
        )) assertFalse(regularFinalizeWakeAccepted(JSONObject(value)))
    }

    @Test fun exactAcceptedMeansWakeOnly() {
        assertTrue(regularFinalizeWakeAccepted(JSONObject("""{"status":"ready","delivery":"accepted"}""")))
    }
}
