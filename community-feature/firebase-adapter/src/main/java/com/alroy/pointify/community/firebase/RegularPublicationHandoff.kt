package com.alroy.pointify.community.firebase

import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** Bounded, not a job scheduler: one private nonce per owner slot. No identity or credential on disk. */
class RegularPublicationHandoff internal constructor(
    noBackupDir: File,
    private val scope: CoroutineScope,
    private val owns: (String) -> Boolean,
    private val submit: suspend (String, Int, String) -> Boolean,
) {
    private val dir = noBackupDir.resolve("regular-finalize-v1")
    private val inFlight = HashSet<Pair<String, RegularPendingReceipt>>()

    private fun file(owner: String, slot: Int): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest(owner.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return AtomicFile(dir.resolve("$key-$slot.json"))
    }

    private fun read(owner: String, slot: Int): RegularPendingReceipt? {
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

    internal suspend fun remember(owner: String, slot: Int, incarnation: String): RegularPendingReceipt {
        check(owns(owner))
        return withContext(Dispatchers.IO) {
            synchronized(diskLock) {
                val old = read(owner, slot)
                if (old?.incarnation == incarnation) return@synchronized old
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
                next
            }
        }.also { check(owns(owner)) }
    }

    internal fun wakeAfterCommit(owner: String, receipt: RegularPendingReceipt) {
        scope.launch { send(owner, receipt) }
    }

    internal fun replayOnHostOpen(owner: String) {
        scope.launch {
            if (!owns(owner)) return@launch
            val pending = withContext(Dispatchers.IO) {
                synchronized(diskLock) {
                    (1..10).mapNotNull { slot -> runCatching { read(owner, slot) }.getOrNull() }
                }
            }
            for (receipt in pending) {
                if (!owns(owner)) break
                send(owner, receipt)
            }
        }
    }

    private suspend fun send(owner: String, receipt: RegularPendingReceipt) {
        val key = owner to receipt
        if (!owns(owner) || !inFlight.add(key)) return
        try {
            // A reservation may exist for a transaction that never committed. The existing
            // server owner/head/receipt transaction refuses it. No status ever starts a new write.
            if (submit(owner, receipt.slot, receipt.nonce) && owns(owner)) withContext(Dispatchers.IO) {
                synchronized(diskLock) {
                    if (read(owner, receipt.slot) == receipt) file(owner, receipt.slot).delete()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No selector, error or credential logging. Remains pending until a later explicit open.
        } finally {
            inFlight.remove(key)
        }
    }

    private companion object { val diskLock = Any() }
}
