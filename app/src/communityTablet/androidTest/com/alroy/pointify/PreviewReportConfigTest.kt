package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreviewReportConfigTest {
    @Test fun reportReceiptRequiresExplicitBooleanOptIn() {
        assertFalse(reportReceiptRequested(JSONObject()))
        assertFalse(
            reportReceiptRequested(JSONObject().put("enableReportNotificationReceipt", false))
        )
        assertFalse(
            reportReceiptRequested(JSONObject().put("enableReportNotificationReceipt", "true"))
        )
        assertTrue(
            reportReceiptRequested(JSONObject().put("enableReportNotificationReceipt", true))
        )
    }
}
