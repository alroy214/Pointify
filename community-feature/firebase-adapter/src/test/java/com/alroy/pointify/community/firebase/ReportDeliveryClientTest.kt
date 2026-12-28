package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityReportDeliveryException
import com.alroy.pointify.community.ReportDeliveryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class ReportDeliveryClientTest {
    @Test
    fun onlyExactDeliveredResponseIsSuccessful() {
        ReportDeliveryClient.confirm(200, "{\"status\":\"delivered\"}".encodeToByteArray())
        val cases = listOf(
            Triple(202, "{\"status\":\"pending\"}", ReportDeliveryStatus.PENDING),
            Triple(400, "{\"status\":\"rejected\"}", ReportDeliveryStatus.REJECTED),
            Triple(401, "{\"status\":\"unauthorized\"}", ReportDeliveryStatus.REJECTED),
            Triple(400, "{\"status\":\"unauthorized\"}", ReportDeliveryStatus.UNCONFIRMED),
            Triple(401, "{\"status\":\"rejected\"}", ReportDeliveryStatus.UNCONFIRMED),
            Triple(503, "{\"status\":\"unknown\"}", ReportDeliveryStatus.UNCONFIRMED),
            Triple(200, "{\"status\":\"pending\"}", ReportDeliveryStatus.UNCONFIRMED),
            Triple(200, "{\"status\":\"delivered\",\"issue\":1}", ReportDeliveryStatus.UNCONFIRMED),
            Triple(202, "{\"status\":\"delivered\"}", ReportDeliveryStatus.UNCONFIRMED),
            Triple(200, "{\"status\":\"pending\",\"status\":\"delivered\"}", ReportDeliveryStatus.UNCONFIRMED),
            Triple(200, "{\"status\":\"delivered\"}{}", ReportDeliveryStatus.UNCONFIRMED),
            Triple(200, "{\"status\":\"delivered\"} trailing", ReportDeliveryStatus.UNCONFIRMED),
            Triple(200, "invalid", ReportDeliveryStatus.UNCONFIRMED),
        )
        for ((code, body, expected) in cases) {
            try {
                ReportDeliveryClient.confirm(code, body.encodeToByteArray())
                fail("Expected non-success for $code")
            } catch (failure: CommunityReportDeliveryException) {
                assertEquals(expected, failure.deliveryStatus)
            }
        }
    }
}
