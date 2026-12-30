package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.ReportAction
import com.alroy.pointify.community.ReportReason
import com.alroy.pointify.community.ReportReceipt
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewReportClientTest {
    @Test fun mismatchedCapturedIdentityAndSwitchedSessionNeverPost() = runBlocking {
        var reads = 0
        var posts = 0
        var active = "A"
        var verified = true
        val verify = { check(active == "A" && verified) }
        val send: (String) -> ReportReceipt = { token ->
            assertEquals("token-A", token)
            posts++
            ReportReceipt.COMPLETED
        }
        val wrongCapture = runCatching {
            pinnedReportReceipt("A", "B", true, verify, { reads++; "token-B" }, send)
        }
        assertTrue(wrongCapture.isFailure)
        assertEquals(0, reads)
        val changedSession = runCatching {
            pinnedReportReceipt("A", "A", true, verify, {
                reads++
                active = "B"
                "token-A"
            }, send)
        }
        assertTrue(changedSession.isFailure)
        active = "A"
        val revokedVerification = runCatching {
            pinnedReportReceipt("A", "A", true, verify, {
                reads++
                verified = false
                "token-A"
            }, send)
        }
        assertTrue(revokedVerification.isFailure)
        assertEquals(0, posts)
        verified = true
        var checks = 0
        val changedAtDispatch = runCatching {
            pinnedReportReceipt("A", "A", true, {
                checks++
                if (checks == 3) active = "B"
                verify()
            }, { "token-A" }, send)
        }
        assertTrue(changedAtDispatch.isFailure)
        assertEquals(0, posts)
        active = "A"
        assertEquals(
            ReportReceipt.COMPLETED,
            pinnedReportReceipt("A", "A", true, verify, { "token-A" }, send)
        )
        assertEquals(1, posts)
    }

    @Test fun submitAndRecoverSendOnlyCanonicalWireAndSameExactReason() {
        val bodies = mutableListOf<String>()
        val client = PreviewReportClient { url, token, body ->
            assertEquals(
                "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/reports/submit",
                url
            )
            assertEquals("fixture-token", token)
            assertTrue(body.size in 1..512)
            bodies += body.toString(Charsets.UTF_8)
            ReportHttpResult(202, "application/json", "{\"status\":\"saved_pending\"}")
        }
        assertEquals(
            ReportReceipt.SAVED_PENDING,
            client.submit("fixture-token", "design_1", ReportReason.SPAM, ReportAction.SUBMIT)
        )
        assertEquals(
            ReportReceipt.SAVED_PENDING,
            client.submit("fixture-token", "design_1", ReportReason.SPAM, ReportAction.RECOVER)
        )
        assertEquals(
            listOf(
                "{\"designId\":\"design_1\",\"reason\":\"spam\",\"action\":\"submit\"}",
                "{\"designId\":\"design_1\",\"reason\":\"spam\",\"action\":\"recover\"}"
            ),
            bodies
        )
        listOf("../secret", "..", ".", "x".repeat(201)).forEach { id ->
            assertTrue(runCatching {
                client.submit("fixture-token", id, ReportReason.SPAM, ReportAction.SUBMIT)
            }.isFailure)
        }
        assertEquals(2, bodies.size)
    }

    @Test fun statusAndCodeMustMatchExactlyAndUnknownDoesNotRetry() {
        val cases = listOf(
            Triple(200, "completed", ReportReceipt.COMPLETED),
            Triple(202, "saved_pending", ReportReceipt.SAVED_PENDING),
            Triple(409, "existing", ReportReceipt.EXISTING),
            Triple(409, "waiting", ReportReceipt.WAITING),
            Triple(429, "retry", ReportReceipt.RETRY),
            Triple(403, "rejected", ReportReceipt.REJECTED),
            Triple(404, "missing", ReportReceipt.MISSING),
            Triple(400, "rejected", ReportReceipt.REJECTED),
            Triple(405, "rejected", ReportReceipt.REJECTED),
            Triple(503, "waiting", ReportReceipt.WAITING),
            Triple(200, "waiting", ReportReceipt.UNKNOWN),
            Triple(302, "completed", ReportReceipt.UNKNOWN)
        )
        cases.forEach { (code, status, expected) ->
            assertEquals(
                expected,
                decodeReportReceipt(
                    ReportHttpResult(code, "application/json", "{\"status\":\"$status\"}")
                )
            )
        }
        val invalid = listOf(
            ReportHttpResult(200, "text/html", "{\"status\":\"completed\"}"),
            ReportHttpResult(200, "application/json", "{\"status\":\"completed\",\"x\":1}"),
            ReportHttpResult(
                200,
                "application/json",
                "{\"status\":\"waiting\",\"status\":\"completed\"}"
            ),
            ReportHttpResult(200, "application/json", " ".repeat(129))
        )
        invalid.forEach { assertEquals(ReportReceipt.UNKNOWN, decodeReportReceipt(it)) }
        var calls = 0
        val timeout = PreviewReportClient { _, _, _ ->
            calls++
            throw IOException("fixture timeout")
        }
        assertEquals(
            ReportReceipt.UNKNOWN,
            timeout.submit("fixture-token", "design_1", ReportReason.SPAM, ReportAction.SUBMIT)
        )
        assertEquals(1, calls)
    }
}
