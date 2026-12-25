package com.alroy.pointify.community.firebase

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    @Test fun timeoutThenOwnerReopenUsesSameNonceAndNeverOtherOwner() = runBlocking {
        val store = MemoryStore()
        var owner = "owner-a"
        val firstCalls = mutableListOf<Triple<String, Int, String>>()
        val first = RegularPublicationHandoff(this, { it == owner }, store, deadlineMillis = 50) { uid, slot, nonce ->
            firstCalls += Triple(uid, slot, nonce)
            awaitCancellation()
        }
        val receipt = first.remember(owner, 2, "100:1")
        first.wakeAfterCommit(owner, receipt).join()
        assertEquals(listOf(Triple(owner, 2, receipt.nonce)), firstCalls)
        assertEquals(RegularGalleryDelivery.Pending, first.deliveryStatus(owner, 2, "100:1"))

        // New handoff instance represents a new process reading the same persistent store.
        val replayCalls = mutableListOf<Triple<String, Int, String>>()
        val reopened = RegularPublicationHandoff(this, { it == owner }, store) { uid, slot, nonce ->
            replayCalls += Triple(uid, slot, nonce)
            true
        }
        owner = "owner-b"
        reopened.replayOnHostOpen(owner).join()
        assertEquals(emptyList<Triple<String, Int, String>>(), replayCalls)
        assertEquals(RegularGalleryDelivery.Unknown, reopened.deliveryStatus("owner-a", 2, "100:1"))
        owner = "owner-a"
        reopened.replayOnHostOpen(owner).join()
        assertEquals(firstCalls, replayCalls)
        assertEquals(RegularGalleryDelivery.Accepted, reopened.deliveryStatus(owner, 2, "100:1"))
        assertEquals(null, store.read(owner, 2))
        reopened.replayOnHostOpen(owner).join()
        assertEquals(firstCalls, replayCalls)
    }

    @Test fun simultaneousWakeAndReplaySubmitOnlyOnceAndNeverClearOtherIncarnation() = runBlocking {
        val store = MemoryStore()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val owner = "owner-a"
        val handoff = RegularPublicationHandoff(this, { it == owner }, store) { _, _, nonce ->
            calls += nonce
            started.complete(Unit)
            release.await()
            true
        }
        val old = handoff.remember(owner, 2, "100:1")
        val send = handoff.wakeAfterCommit(owner, old)
        started.await()
        handoff.replayOnHostOpen(owner).join()
        assertEquals(listOf(old.nonce), calls)
        val new = handoff.remember(owner, 2, "101:2")
        release.complete(Unit)
        send.join()
        assertEquals(new, store.read(owner, 2))
        assertEquals(RegularGalleryDelivery.Unknown, handoff.deliveryStatus(owner, 2, "100:1"))
        assertEquals(RegularGalleryDelivery.Pending, handoff.deliveryStatus(owner, 2, "101:2"))
        handoff.wakeAfterCommit(owner, old).join()
        assertEquals(listOf(old.nonce), calls)
    }

    @Test fun rejectedReservationAndAccountChangeKeepExactReceiptForLaterVerifiedOpen() = runBlocking {
        val store = MemoryStore()
        var owner = "owner-a"
        var response = false
        val calls = mutableListOf<String>()
        val handoff = RegularPublicationHandoff(this, { it == owner }, store) { _, _, nonce ->
            calls += nonce
            if (response) owner = "owner-b"
            response
        }
        val receipt = handoff.remember(owner, 3, "100:1")
        handoff.wakeAfterCommit(owner, receipt).join()
        assertEquals(receipt, store.read(owner, 3))
        response = true
        handoff.replayOnHostOpen(owner).join()
        assertEquals(listOf(receipt.nonce, receipt.nonce), calls)
        assertEquals(receipt, store.read("owner-a", 3))
        assertEquals(RegularGalleryDelivery.Unknown, handoff.deliveryStatus("owner-a", 3, "100:1"))
    }

    private class MemoryStore : RegularReceiptStore {
        private val receipts = mutableMapOf<Pair<String, Int>, RegularPendingReceipt>()
        override fun read(owner: String, slot: Int) = receipts[owner to slot]
        override fun remember(owner: String, slot: Int, incarnation: String): RegularPendingReceipt {
            val key = owner to slot
            return receipts[key]?.takeIf { it.incarnation == incarnation }
                ?: RegularPendingReceipt(slot, incarnation, newRegularPublicationOperationId()).also { receipts[key] = it }
        }
        override fun clearIfCurrent(owner: String, receipt: RegularPendingReceipt): Boolean {
            val key = owner to receipt.slot
            if (receipts[key] != receipt) return false
            receipts.remove(key)
            return true
        }
    }
}
