package com.alroy.pointify

import android.os.SystemClock
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

// Render admits one creator lookup at a time. Do not occupy artwork permits
// while queued, and never launch a lookup just because a cache is created.
private val expertCreatorNetwork = Mutex()
private const val MAX_CREATOR_PROOFS = 128
private const val CREATOR_PROOF_WAIT_MS = 65_000L
internal const val CREATOR_PROOF_FRESH_MS = 120_000L
internal data class ExpertCreatorReceipt(val proof: ExpertSourceCreator, val expiresAt: Long) {
    fun isFresh(now: Long = SystemClock.elapsedRealtime()): Boolean = now < expiresAt
}
private data class CreatorProofKey(val record: ExpertGuestRecipe, val projection: String)

// Keep the existing retry delay outside the global network gate: another
// visible item's one admitted request may proceed while this one backs off.
internal suspend fun <T> serializedExpertCreatorRequest(
    current: suspend () -> Boolean,
    lookup: suspend () -> T
): T = expertCreatorNetwork.withLock {
    currentCoroutineContext().ensureActive()
    check(current())
    currentCoroutineContext().ensureActive()
    lookup()
}

/** Shared only within a loaded guest snapshot; no persistent owner cache. */
internal class ExpertCreatorProofMemo(
    private val scope: CoroutineScope,
    private val waitMs: Long = CREATOR_PROOF_WAIT_MS,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) {
    init {
        require(waitMs in 1..CREATOR_PROOF_WAIT_MS)
    }
    private val lock = Any()
    private var revision = 0L
    private data class Entry(
        val marker: Any,
        val task: Deferred<Result<ExpertCreatorReceipt?>>,
        var receipt: ExpertCreatorReceipt? = null,
        var waiters: Int = 0
    )
    private val entries = LinkedHashMap<CreatorProofKey, Entry>(16, .75f, true)

    fun invalidate(next: Long) = synchronized(lock) {
        require(next > revision)
        revision = next
        val old = entries.values.map { it.task }
        entries.clear()
        old.forEach { it.cancel() }
    }

    fun freshReceipt(
        record: ExpertGuestRecipe,
        projection: String,
        expected: Long
    ): ExpertCreatorReceipt? = synchronized(lock) {
        if (expected != revision) {
            null
        } else {
            entries[CreatorProofKey(record, projection)]?.receipt?.takeIf {
                it.isFresh(clock()) && it.proof.matches(record.id, record.digest)
            }
        }
    }

    suspend fun resolve(
        record: ExpertGuestRecipe,
        projection: String,
        expected: Long,
        current: () -> Boolean,
        lookup: suspend () -> ExpertSourceCreator?
    ): ExpertCreatorReceipt? {
        if (!current() || !projection.matches(Regex("[0-9a-f]{64}"))) return null
        val key = CreatorProofKey(record, projection)
        val entry = admit(key, expected, current, lookup)
        return entry?.let { awaitEntry(key, it, expected, current) }
    }

    private fun admit(
        key: CreatorProofKey,
        expected: Long,
        current: () -> Boolean,
        lookup: suspend () -> ExpertSourceCreator?
    ): Entry? = synchronized(lock) {
        if (expected != revision || !current()) return@synchronized null
        val previous = entries[key]
        if (previous?.receipt?.isFresh(clock()) == false) entries.remove(key)
        (entries[key] ?: createEntry(key, current, lookup))?.also { it.waiters++ }
    }

    // Called only with lock held; never evict an in-flight request.
    private fun createEntry(
        key: CreatorProofKey,
        current: () -> Boolean,
        lookup: suspend () -> ExpertSourceCreator?
    ): Entry? {
        if (entries.size >= MAX_CREATOR_PROOFS) {
            val completed = entries.entries.firstOrNull { it.value.task.isCompleted }
                ?: return null
            entries.remove(completed.key)
        }
        val marker = Any()
        fun discard() = synchronized(lock) {
            if (entries[key]?.marker === marker) entries.remove(key)
        }
        val created = scope.async<Result<ExpertCreatorReceipt?>>(start = CoroutineStart.LAZY) {
            val outcome = lookupOutcome(key.record, current, lookup)
            // Do not retain absence/error even if every waiter left.
            val receipt = outcome.getOrNull()
            if (!current() || receipt == null) {
                discard()
            } else {
                synchronized(lock) {
                    entries[key]?.takeIf { it.marker === marker }?.receipt = receipt
                }
            }
            outcome
        }
        val createdEntry = Entry(marker, created)
        entries[key] = createdEntry
        created.invokeOnCompletion { cause -> if (cause != null) discard() }
        return createdEntry
    }

    private suspend fun lookupOutcome(
        record: ExpertGuestRecipe,
        current: () -> Boolean,
        lookup: suspend () -> ExpertSourceCreator?
    ): Result<ExpertCreatorReceipt?> = try {
        withTimeoutOrNull(waitMs) {
            if (!current()) {
                Result.success<ExpertCreatorReceipt?>(null)
            } else {
                guestRead {
                    val proofStarted = clock()
                    lookup()?.takeIf { it.matches(record.id, record.digest) }
                        ?.let { ExpertCreatorReceipt(it, proofStarted + CREATOR_PROOF_FRESH_MS) }
                }
            }
        } ?: Result.failure(ExpertCreatorTemporarilyUnavailable())
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        Result.failure(IllegalStateException("Creator proof unavailable"))
    }

    private suspend fun awaitEntry(
        key: CreatorProofKey,
        entry: Entry,
        expected: Long,
        current: () -> Boolean
    ): ExpertCreatorReceipt? = try {
        val result = entry.task.await()
        if (!current() || synchronized(lock) { expected != revision }) {
            null
        } else {
            result.getOrThrow()
            result.getOrNull()?.takeIf {
                it.isFresh(clock()) && it.proof.matches(key.record.id, key.record.digest)
            }
        }
    } finally {
        synchronized(lock) {
            entry.waiters--
            // Overlapping card/detail requests share work. When the last
            // visible consumer leaves, cancel queued, active or retrying
            // work instead of keeping an orphan in the Studio scope.
            if (entry.waiters == 0 && !entry.task.isCompleted) {
                if (entries[key] === entry) entries.remove(key)
                entry.task.cancel()
            }
        }
    }
}

internal fun expertCreatorPresentation(
    previous: Result<ExpertCreatorReceipt?>?,
    received: ExpertCreatorReceipt?,
    expired: Boolean,
    eligible: Boolean,
    record: ExpertGuestRecipe,
    expected: Long
): ExpertCreatorPresentation {
    // A one-shot local UI expiry never launches network work. Check the actual
    // monotonic deadline synchronously too, including old click closures.
    val current = previous?.takeUnless { expired || received?.isFresh() == false }
    val receipt = current?.getOrNull()?.takeIf { it.proof.matches(record.id, record.digest) }
    val proof = receipt?.proof
    val availability = when {
        !eligible || proof != null -> ExpertCreatorAvailability.Unknown
        current == null -> ExpertCreatorAvailability.Loading
        current.isFailure -> ExpertCreatorAvailability.Unavailable
        else -> ExpertCreatorAvailability.Unknown
    }
    return ExpertCreatorPresentation(receipt, availability, expected)
}
