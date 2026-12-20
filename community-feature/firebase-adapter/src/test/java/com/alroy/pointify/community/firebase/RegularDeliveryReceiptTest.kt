package com.alroy.pointify.community.firebase

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RegularDeliveryReceiptTest {
    private val expected = RegularDeliveryIdentity("owner", 44)
    private val committed = CommittedRegularVisibility(4, "1234:5")
    private val token = "fictional-test-token"

    @Test
    fun distinguishesQueueAcceptanceFromPendingAndLegacy() {
        assertEquals(RegularDeliveryReceipt.ACCEPTED, decodeRegularDeliveryReceipt(
            200, """{"status":"reconciled","delivery":"accepted"}"""
        ))
        assertEquals(RegularDeliveryReceipt.PENDING, decodeRegularDeliveryReceipt(
            200, """{ "delivery": "pending", "status": "reconciled" }"""
        ))
        assertEquals(RegularDeliveryReceipt.LEGACY_NO_RECEIPT, decodeRegularDeliveryReceipt(
            200, """{"status":"reconciled"}"""
        ))
        assertEquals(RegularDeliveryReceipt.UNAVAILABLE, decodeRegularDeliveryReceipt(
            503, """{"status":"unavailable"}"""
        ))
    }

    @Test
    fun rejectsInexactKeysValuesAndStatuses() {
        val accepted = """{"status":"reconciled","delivery":"accepted"}"""
        for ((code, body) in listOf(
            409 to accepted,
            503 to accepted,
            200 to """{"status":"ready","delivery":"accepted"}""",
            200 to """{"status":"reconciled","delivery":true}""",
            200 to """{"status":"reconciled","delivery":"accepted","delivery":"pending"}""",
            200 to """{"status":"reconciled","delivery":"accepted","revision":1}""",
        )) {
            assertEquals(RegularDeliveryReceipt.STOP, decodeRegularDeliveryReceipt(code, body))
        }
    }

    @Test
    fun sendsOnlyNegotiatedExistingReconcileRequest() = runBlocking {
        val result = requestRegularDeliveryReceipt(committed, expected, { expected }, { expected.uid to token }) {
            path, actualToken, body ->
            assertEquals("regular/slots/4/reconcile", path)
            assertEquals(token, actualToken)
            assertEquals(setOf("incarnation", "deliveryReceipt"), body.keys().asSequence().toSet())
            assertEquals("1234:5", body.getString("incarnation"))
            assertEquals(1, body.getInt("deliveryReceipt"))
            200 to """{"status":"reconciled","delivery":"pending"}"""
        }
        assertEquals(RegularDeliveryReceipt.PENDING, result)
    }

    @Test
    fun disallowsTokenAndReceiptAcrossSignOutOrGenerationChange() = runBlocking {
        var current: RegularDeliveryIdentity? = null
        val signedOut = requestRegularDeliveryReceipt(committed, expected, { current }, { error("no auth") }) {
            _, _, _ -> error("no request")
        }
        assertEquals(RegularDeliveryReceipt.STOP, signedOut)

        current = expected
        val stale = requestRegularDeliveryReceipt(committed, expected, { current }, {
            current = expected.copy(generationMs = 45)
            expected.uid to token
        }) { _, _, _ -> error("no request") }
        assertEquals(RegularDeliveryReceipt.STOP, stale)

        current = expected
        val after = requestRegularDeliveryReceipt(committed, expected, { current }, { expected.uid to token }) {
            _, _, _ ->
            current = null
            200 to """{"status":"reconciled","delivery":"accepted"}"""
        }
        assertEquals(RegularDeliveryReceipt.STOP, after)
    }
}
