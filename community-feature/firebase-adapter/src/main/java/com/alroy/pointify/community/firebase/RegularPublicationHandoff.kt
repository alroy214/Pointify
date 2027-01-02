package com.alroy.pointify.community.firebase

import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Job
import org.json.JSONObject

internal data class RegularPendingReceipt(val slot: Int, val incarnation: String, val nonce: String) {
    init {
        require(slot in 1..10 && incarnation.matches(Regex("[1-9][0-9]{0,10}:(0|[1-9][0-9]{0,8})")))
        require(nonce.matches(Regex("[a-f0-9]{64}")))
    }
}

internal fun regularFinalizeWakeAccepted(body: JSONObject): Boolean {
    if (body.keys().asSequence().toSet() != setOf("status", "delivery") || body.opt("status") != "ready") {
        return false // Old server's "ready" proves no wake acknowledgement.
    }
    return body.opt("delivery") == "accepted"
}

internal interface RegularReceiptStore {
    fun read(owner: String, slot: Int): RegularPendingReceipt?
    fun remember(owner: String, slot: Int, incarnation: String): RegularPendingReceipt
    fun clearIfCurrent(owner: String, receipt: RegularPendingReceipt): Boolean
}

private class AtomicRegularReceiptStore(noBackupDir: File) : RegularReceiptStore {
    private val dir = noBackupDir.resolve("regular-finalize-v1")
    private fun file(owner: String, slot: Int): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest(owner.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return AtomicFile(dir.resolve("$key-$slot.json"))
    }

    override fun read(owner: String, slot: Int): RegularPendingReceipt? {
        val target = file(owner, slot)
        return try {
            target.openRead().use { input ->
                val buffer = ByteArray(513)
                var count = 0
                while (count < buffer.size) {
                    val n = input.read(buffer, count, buffer.size - count)
                    if (n < 0) break
                    require(n > 0)
                    count += n
                }
                val bytes = buffer.copyOf(count)
                require(bytes.size in 1..512)
                val json = JSONObject(bytes.decodeToString())
                require(json.keys().asSequence().toSet() == setOf("incarnation", "nonce"))
                RegularPendingReceipt(slot, json.getString("incarnation"), json.getString("nonce"))
            }
        } catch (_: java.io.FileNotFoundException) {
            null
        }
    }

    override fun remember(owner: String, slot: Int, incarnation: String): RegularPendingReceipt {
        val old = read(owner, slot)
        if (old?.incarnation == incarnation) return old
        val next = RegularPendingReceipt(slot, incarnation, newRegularPublicationOperationId())
        check(dir.isDirectory || dir.mkdirs())
        val target = file(owner, slot)
        val stream = target.startWrite()
        try {
            stream.write(JSONObject().put("incarnation", incarnation).put("nonce", next.nonce)
                .toString().encodeToByteArray())
            target.finishWrite(stream)
        } catch (failure: Exception) {
            target.failWrite(stream)
            throw failure
        }
        return next
    }

    override fun clearIfCurrent(owner: String, receipt: RegularPendingReceipt): Boolean {
        if (read(owner, receipt.slot) != receipt) return false
        val target = file(owner, receipt.slot)
        target.delete()
        return read(owner, receipt.slot) == null
    }
}

/** Only a positive server acknowledgement is accepted; absence is not evidence of delivery. */
enum class RegularGalleryDelivery { Unknown, Pending, Accepted }

/** Bounded foreground handoff, not a scheduler. One private nonce per owner slot. */
class RegularPublicationHandoff internal constructor(
    private val scope: CoroutineScope,
    private val owns: (String) -> Boolean,
    private val store: RegularReceiptStore,
    private val deadlineMillis: Long = 35_000,
    private val submit: suspend (String, Int, String) -> Boolean,
) {
    internal constructor(
        noBackupDir: File,
        scope: CoroutineScope,
        owns: (String) -> Boolean,
        submit: suspend (String, Int, String) -> Boolean,
    ) : this(scope, owns, AtomicRegularReceiptStore(noBackupDir), submit = submit)

    private val inFlight = HashSet<Pair<String, RegularPendingReceipt>>()
    private val accepted = HashMap<Pair<String, Int>, String>()
    private val recoveryInFlight = HashSet<Triple<String, Int, String>>()

    internal suspend fun remember(owner: String, slot: Int, incarnation: String): RegularPendingReceipt {
        check(owns(owner))
        return withContext(Dispatchers.IO) {
            synchronized(diskLock) { store.remember(owner, slot, incarnation) }
        }.also { check(owns(owner)) }
    }

    /** No identity or nonce leaves this owner-bound read. Unknown is intentionally fail-closed. */
    suspend fun deliveryStatus(owner: String, slot: Int, incarnation: String): RegularGalleryDelivery {
        if (!owns(owner) || slot !in 1..10) return RegularGalleryDelivery.Unknown
        val observed = try {
            withContext(Dispatchers.IO) {
                synchronized(diskLock) {
                    val pending = store.read(owner, slot)
                    when {
                        pending?.incarnation == incarnation -> RegularGalleryDelivery.Pending
                        pending != null -> RegularGalleryDelivery.Unknown
                        accepted[owner to slot] == incarnation -> RegularGalleryDelivery.Accepted
                        else -> RegularGalleryDelivery.Unknown
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return RegularGalleryDelivery.Unknown
        }
        return if (owns(owner)) observed else RegularGalleryDelivery.Unknown
    }

    /** Explicit recovery of an already-current owned item, never creates or changes a receipt. */
    internal suspend fun recoverExact(
        owner: String, slot: Int, incarnation: String,
        request: suspend (String, Int, String) -> Boolean,
    ): RegularGalleryDelivery {
        if (!owns(owner) || slot !in 1..10 || !incarnation.matches(Regex("[1-9][0-9]{0,10}:(0|[1-9][0-9]{0,8})"))) return RegularGalleryDelivery.Unknown
        val status = deliveryStatus(owner, slot, incarnation)
        if (status != RegularGalleryDelivery.Unknown) return status
        val key = Triple(owner, slot, incarnation)
        val start = synchronized(diskLock) {
            when {
                !recoveryInFlight.add(key) -> RegularGalleryDelivery.Pending
                else -> RegularGalleryDelivery.Unknown
            }
        }
        if (start != RegularGalleryDelivery.Unknown) return if (owns(owner)) start else RegularGalleryDelivery.Unknown
        try {
            val (noPending, alreadyAccepted) = withContext(Dispatchers.IO) {
                synchronized(diskLock) { (store.read(owner, slot) == null) to (accepted[owner to slot] == incarnation) }
            }
            if (!noPending || !owns(owner)) return RegularGalleryDelivery.Unknown
            if (alreadyAccepted) return RegularGalleryDelivery.Accepted
            if (withTimeoutOrNull(deadlineMillis) { request(owner, slot, incarnation) } != true || !owns(owner)) return RegularGalleryDelivery.Unknown
            val recorded = withContext(Dispatchers.IO) {
                synchronized(diskLock) {
                    if (!owns(owner) || store.read(owner, slot) != null) false else {
                        accepted[owner to slot] = incarnation
                        true
                    }
                }
            }
            return if (recorded && owns(owner)) RegularGalleryDelivery.Accepted else RegularGalleryDelivery.Unknown
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return RegularGalleryDelivery.Unknown
        } finally {
            synchronized(diskLock) { recoveryInFlight.remove(key) }
        }
    }

    internal fun wakeAfterCommit(owner: String, receipt: RegularPendingReceipt): Job =
        scope.launch { send(owner, receipt) }

    internal fun replayOnHostOpen(owner: String): Job = scope.launch {
        if (!owns(owner)) return@launch
        val pending = withContext(Dispatchers.IO) {
            synchronized(diskLock) {
                (1..10).mapNotNull { slot -> runCatching { store.read(owner, slot) }.getOrNull() }
            }
        }
        for (receipt in pending) {
            if (!owns(owner)) break
            send(owner, receipt)
        }
    }

    private suspend fun send(owner: String, receipt: RegularPendingReceipt) {
        val key = owner to receipt
        if (!owns(owner) || !synchronized(diskLock) { inFlight.add(key) }) return
        try {
            // A replay snapshot may be stale after another acknowledgement or replacement.
            val current = withContext(Dispatchers.IO) { synchronized(diskLock) { store.read(owner, receipt.slot) == receipt } }
            if (!current || !owns(owner)) return
            // The server refuses reservations whose first transaction never committed.
            // Bound one attempt; retry only on a later real host entry, using the same nonce.
            val acknowledged = withTimeoutOrNull(deadlineMillis) { submit(owner, receipt.slot, receipt.nonce) } == true
            if (acknowledged && owns(owner)) {
                withContext(Dispatchers.IO) {
                    synchronized(diskLock) {
                        if (owns(owner) && store.clearIfCurrent(owner, receipt)) {
                            accepted[owner to receipt.slot] = receipt.incarnation
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No selector, error or credential logging. Retain same nonce until a later host open.
        } finally {
            synchronized(diskLock) { inFlight.remove(key) }
        }
    }

    private companion object { val diskLock = Any() }
}
