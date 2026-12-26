package com.alroy.pointify.community.firebase

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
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

    @Test fun explicitRecoveryUsesOnlyExistingSlotIncarnationAndNeverCreatesNonce() = runBlocking {
        val body = exactRegularRecoveryBody(2, "100:1")
        assertEquals(setOf("incarnation", "deliveryReceipt"), body.keys().asSequence().toSet())
        assertEquals("100:1", body.getString("incarnation"))
        assertEquals(1, body.getInt("deliveryReceipt"))
        assertFalse(body.has("candidateNonce"))
        val store = MemoryStore()
        val owner = "owner-a"
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<Triple<String, Int, String>>()
        val handoff = RegularPublicationHandoff(this, { it == owner }, store) { _, _, _ -> error("not a new publication") }
        suspend fun request(uid: String, slot: Int, incarnation: String): Boolean {
            calls += Triple(uid, slot, incarnation)
            started.complete(Unit)
            release.await()
            return true
        }
        assertEquals(RegularGalleryDelivery.Unknown, handoff.recoverExact("owner-b", 2, "100:1", ::request))
        assertEquals(RegularGalleryDelivery.Unknown, handoff.recoverExact(owner, 11, "100:1", ::request))
        val first = async { handoff.recoverExact(owner, 2, "100:1", ::request) }
        started.await()
        assertEquals(RegularGalleryDelivery.Pending, handoff.recoverExact(owner, 2, "100:1", ::request))
        release.complete(Unit)
        assertEquals(RegularGalleryDelivery.Accepted, first.await())
        assertEquals(RegularGalleryDelivery.Accepted, handoff.recoverExact(owner, 2, "100:1", ::request))
        assertEquals(listOf(Triple(owner, 2, "100:1")), calls)
        assertEquals(null, store.read(owner, 2))
        // The same host may have accepted an old incarnation before a newer pending one appears.
        val successor = handoff.remember(owner, 2, "101:2")
        assertEquals(RegularGalleryDelivery.Unknown, handoff.recoverExact(owner, 2, "100:1", ::request))
        assertEquals(successor, store.read(owner, 2))
        assertEquals(listOf(Triple(owner, 2, "100:1")), calls)
    }

    @Test fun explicitRecoveryDoesNotReplacePendingReceiptOrAcceptRejectedSource() = runBlocking {
        val store = MemoryStore()
        val owner = "owner-a"
        val handoff = RegularPublicationHandoff(this, { it == owner }, store) { _, _, _ -> error("not a new publication") }
        val receipt = handoff.remember(owner, 2, "100:1")
        var attempts = 0
        val request: suspend (String, Int, String) -> Boolean = { _, _, _ -> attempts++; false }
        assertEquals(RegularGalleryDelivery.Pending, handoff.recoverExact(owner, 2, "100:1", request))
        assertEquals(RegularGalleryDelivery.Unknown, handoff.recoverExact(owner, 2, "101:1", request))
        assertEquals(0, attempts)
        assertEquals(receipt, store.read(owner, 2))
        assertEquals(RegularGalleryDelivery.Unknown, handoff.recoverExact(owner, 3, "101:1", request))
        assertEquals(1, attempts)
        assertEquals(null, store.read(owner, 3))
    }

    @Test fun statusSnapshotCannotCombineOldDiskReadWithLaterAcceptance() = runBlocking {
        val store = MemoryStore()
        val owner = "owner-a"
        var fenceCalls = 0
        var interleave = true
        lateinit var handoff: RegularPublicationHandoff
        handoff = RegularPublicationHandoff(this, { uid ->
            // Deterministically advance state at the final owner fence after the IO read.
            // The old split-lock implementation then read the new cached acknowledgement
            // against its old absence snapshot, despite the new pending incarnation.
            if (interleave && ++fenceCalls == 2) {
                interleave = false
                runBlocking {
                    assertEquals(RegularGalleryDelivery.Accepted,
                        handoff.recoverExact(owner, 2, "100:1") { _, _, _ -> true })
                    handoff.remember(owner, 2, "101:2")
                }
            }
            uid == owner
        }, store) { _, _, _ -> error("not a new publication") }
        assertEquals(RegularGalleryDelivery.Unknown, handoff.deliveryStatus(owner, 2, "100:1"))
        assertFalse(interleave)
        assertEquals(RegularGalleryDelivery.Unknown, handoff.deliveryStatus(owner, 2, "100:1"))
        assertEquals(RegularGalleryDelivery.Pending, handoff.deliveryStatus(owner, 2, "101:2"))
        assertEquals("101:2", store.read(owner, 2)?.incarnation)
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
