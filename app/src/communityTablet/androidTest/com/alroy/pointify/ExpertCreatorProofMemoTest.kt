package com.alroy.pointify

import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** No provider/network: deterministic gates with synthetic verified records. */
class ExpertCreatorProofMemoTest {
    private val projection = "f".repeat(64)

    @Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
    private fun item(id: Char, digest: Char = 'd') = ExpertGuestRecipe(
        id.toString().repeat(64),
        "image/png",
        digest.toString().repeat(64),
        .5,
        .5
    )

    private suspend fun ExpertCreatorProofMemo.resolveProof(
        row: ExpertGuestRecipe,
        projection: String,
        revision: Long,
        current: () -> Boolean,
        lookup: suspend () -> ExpertSourceCreator?
    ) = resolve(row, projection, revision, current, lookup)?.proof

    private fun proof(row: ExpertGuestRecipe) =
        ExpertSourceCreator(row.id, row.digest, "a".repeat(32), "@lunar_otter_1234")

    @Test
    fun threeConcurrentCardsSerializeAndDetailJoinsExistingProofAfterCardLeaves() = runBlocking {
        withTimeout(5_000) {
            val cache = ExpertCreatorProofMemo(this)
            val rows = listOf(item('1'), item('2'), item('3'))
            val entered = rows.map { CompletableDeferred<Unit>() }
            val release = rows.map { CompletableDeferred<Unit>() }
            var calls = 0
            var active = 0
            var maximum = 0
            suspend fun load(row: ExpertGuestRecipe): ExpertSourceCreator? =
                cache.resolveProof(row, projection, 0L, { true }) {
                    serializedExpertCreatorRequest({ true }) {
                        val index = rows.indexOf(row)
                        calls++
                        active++
                        maximum = maxOf(maximum, active)
                        try {
                            entered[index].complete(Unit)
                            release[index].await()
                            proof(row)
                        } finally {
                            active--
                        }
                    }
                }

            val cards = rows.map { row -> async { load(row) } }
            entered[0].await()
            val detail = async { load(rows[0]) }
            yield()
            cards[0].cancelAndJoin() // leaving card must not cancel shared proof
            assertEquals(1, calls)
            assertTrue(!entered[1].isCompleted && !entered[2].isCompleted)
            release[0].complete(Unit)
            assertEquals(proof(rows[0]), detail.await())
            entered[1].await()
            release[1].complete(Unit)
            assertEquals(proof(rows[1]), cards[1].await())
            entered[2].await()
            release[2].complete(Unit)
            assertEquals(proof(rows[2]), cards[2].await())
            assertEquals(proof(rows[0]), load(rows[0])) // gallery remount
            assertEquals(3, calls)
            assertEquals(1, maximum)
        }
    }

    @Test
    fun snapshotAndOpaqueIdentityGuardCacheAndCancelInflight() = runBlocking {
        withTimeout(5_000) {
            val cache = ExpertCreatorProofMemo(this)
            val row = item('1')
            var revision = 0L
            var visible = true
            var calls = 0
            suspend fun load(proj: String, record: ExpertGuestRecipe = row): ExpertSourceCreator? {
                val expected = revision
                return cache.resolveProof(record, proj, expected, {
                    visible && revision == expected
                }) {
                    calls++
                    proof(record)
                }
            }
            assertEquals(proof(row), load(projection))
            assertEquals(proof(row), load(projection))
            assertEquals(1, calls)
            visible = false
            assertNull(load(projection)) // hide/erase gate blocks even a cache hit
            visible = true
            revision = 1L
            cache.invalidate(revision)
            assertEquals(proof(row), load(projection)) // same record, fresh snapshot
            assertEquals(proof(row), load("e".repeat(64))) // different opaque projection
            assertEquals(proof(item('1', 'c')), load(projection, item('1', 'c')))
            assertEquals(4, calls)
            val entered = CompletableDeferred<Unit>()
            val blocked = async {
                cache.resolveProof(item('2'), projection, revision, { revision == 1L }) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
            entered.await()
            revision = 2L
            cache.invalidate(revision)
            assertTrue(runCatching { blocked.await() }.isFailure)
            assertEquals(proof(row), load(projection))
            assertEquals(5, calls)
        }
    }

    @Test
    fun transientMissingWrongDigestAndCancellationNeverBecomeCachedIdentity() = runBlocking {
        val cache = ExpertCreatorProofMemo(this)
        val row = item('1')
        var calls = 0
        suspend fun resolve(lookup: suspend () -> ExpertSourceCreator?) =
            cache.resolveProof(row, projection, 0L, { true }) {
                calls++
                lookup()
            }
        assertTrue(
            runCatching {
                resolve { throw ExpertCreatorTemporarilyUnavailable() }
            }.isFailure
        )
        assertNull(resolve { null })
        assertNull(resolve { proof(item('1', 'c')) })
        assertEquals(proof(row), resolve { proof(row) })
        assertEquals(proof(row), resolve { error("must not read again") })
        assertEquals(4, calls)
    }

    @Test
    fun totalWaitTimeoutLeavesNoCachedFailure() = runBlocking {
        withTimeout(5_000) {
            val cache = ExpertCreatorProofMemo(this, waitMs = 15L)
            val row = item('1')
            val timed = runCatching {
                cache.resolveProof(row, projection, 0L, { true }) { awaitCancellation() }
            }
            assertTrue(timed.exceptionOrNull() is ExpertCreatorTemporarilyUnavailable)
            assertEquals(
                proof(row),
                cache.resolveProof(row, projection, 0L, {
                    true
                }) { proof(row) }
            )
        }
    }

    @Test
    fun lastConsumerLeavesCancelsOrphanAndNextMountCanResolve() = runBlocking {
        withTimeout(5_000) {
            val row = item('1')
            val cache = ExpertCreatorProofMemo(this)
            val entered = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val card = async {
                cache.resolveProof(row, projection, 0L, { true }) {
                    entered.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
            }
            entered.await()
            card.cancelAndJoin()
            cancelled.await()
            assertEquals(
                proof(row),
                cache.resolveProof(row, projection, 0L, {
                    true
                }) { proof(row) }
            )
        }
    }

    @Test
    fun actualSourceEqualQuietSnapshotRetainsRevisionChangedOpaqueAndFailureInvalidate() {
        val source = FirestoreExpertGuestSource()
        val row = item('1')
        // Private state methods are invoked only in this offline fixture; no
        // production test setter, source read, or provider call is added.
        val begin = source.javaClass.getDeclaredMethod(
            "beginProofRefresh",
            Boolean::class.javaPrimitiveType
        )
            .apply { isAccessible = true }
        val commit = source.javaClass.getDeclaredMethod(
            "replaceSnapshot",
            Map::class.java,
            Long::class.javaPrimitiveType
        )
            .apply { isAccessible = true }
        val fail = source.javaClass.getDeclaredMethod(
            "failProofRefresh",
            Long::class.javaPrimitiveType
        )
            .apply { isAccessible = true }
        fun start(explicit: Boolean) = begin.invoke(source, explicit) as Long
        fun finish(ticket: Long, opaque: String) {
            commit.invoke(source, mapOf(row to opaque), ticket)
        }
        finish(start(true), projection)
        val first = source.creatorProofRevision
        assertTrue(source.creatorProofCurrent(row, first))
        val quiet = start(false)
        assertEquals(first, source.creatorProofRevision)
        finish(quiet, projection)
        assertEquals(first, source.creatorProofRevision)
        assertTrue(source.creatorProofCurrent(row, first))
        finish(start(false), "e".repeat(64))
        val changed = source.creatorProofRevision
        assertTrue(changed > first)
        assertTrue(!source.creatorProofCurrent(row, first))
        fail.invoke(source, start(false))
        assertTrue(!source.creatorProofReady)
        assertTrue(!source.creatorProofCurrent(row, changed))
        val interrupted = start(true)
        fail.invoke(source, interrupted)
        assertTrue(!source.creatorProofReady)
        finish(start(true), projection)
        assertTrue(source.creatorProofReady)
        assertTrue(!source.creatorProofCurrent(row, changed))
    }

    @Test
    fun sameVisibleProjectionDoesNotRenewExpiredProofAndRevocationReturnsNull() = runBlocking {
        var now = 1_000L
        val cache = ExpertCreatorProofMemo(this, clock = { now })
        val row = item('1')
        val receipt = requireNotNull(cache.resolve(row, projection, 0L, { true }) { proof(row) })
        now += CREATOR_PROOF_FRESH_MS - 1
        assertEquals(receipt, cache.freshReceipt(row, projection, 0L))
        assertNull(cache.freshReceipt(row, "e".repeat(64), 0L))
        assertNull(cache.freshReceipt(row, projection, 1L))
        assertEquals(receipt, cache.resolve(row, projection, 0L, { true }) { error("still fresh") })
        now++
        assertTrue(!receipt.isFresh(now))
        assertNull(cache.freshReceipt(row, projection, 0L))
        // Same row, creator revoked/404.
        assertNull(cache.resolve(row, projection, 0L, { true }) { null })
        assertNull(cache.resolve(row, projection, 0L, { true }) { null })
    }

    @Test
    fun foregroundStopRevokesProofDespiteUnchangedMediaAndResume() {
        val source = FirestoreExpertGuestSource()
        val row = item('1')
        val begin = source.javaClass.getDeclaredMethod(
            "beginProofRefresh",
            Boolean::class.javaPrimitiveType
        )
            .apply { isAccessible = true }
        val commit = source.javaClass.getDeclaredMethod(
            "replaceSnapshot",
            Map::class.java,
            Long::class.javaPrimitiveType
        )
            .apply { isAccessible = true }
        commit.invoke(source, mapOf(row to projection), begin.invoke(source, true))
        val old = source.creatorProofRevision
        assertTrue(source.creatorProofCurrent(row, old))
        source.setCreatorForeground(false)
        assertTrue(!source.creatorProofCurrent(row, old))
        source.setCreatorForeground(true)
        assertTrue(source.creatorProofReady)
        assertTrue(!source.creatorProofCurrent(row, old))
        assertTrue(source.creatorProofCurrent(row, source.creatorProofRevision))
    }

    @Test
    fun canonicalShareProjectionRequiresCurrentExactCreatorReceiptAndForeground() = runBlocking {
        val source = FirestoreExpertGuestSource(canonicalShareEnabled = true, scope = this)
        val row = item('1')
        val begin = source.javaClass.getDeclaredMethod(
            "beginProofRefresh",
            Boolean::class.javaPrimitiveType
        )
            .apply { isAccessible = true }
        val commit = source.javaClass.getDeclaredMethod(
            "replaceSnapshot",
            Map::class.java,
            Long::class.javaPrimitiveType
        )
            .apply { isAccessible = true }
        val memo = source.javaClass.getDeclaredField("creatorMemo").apply { isAccessible = true }
            .get(source) as ExpertCreatorProofMemo
        commit.invoke(source, mapOf(row to projection), begin.invoke(source, true))
        val revision = source.creatorProofRevision
        assertNull(source.canonicalShareProjection(row))
        assertEquals(
            proof(row),
            memo.resolve(row, projection, revision, {
                source.creatorProofCurrent(row, revision)
            }) {
                proof(row)
            }?.proof
        )
        val first = requireNotNull(source.canonicalShareProjection(row))
        assertNull(source.canonicalShareProjection(item('1', 'c')))
        source.setCreatorForeground(false)
        assertNull(source.canonicalShareProjection(row))
        source.setCreatorForeground(true)
        assertNull(source.canonicalShareProjection(row))
        val next = source.creatorProofRevision
        assertEquals(
            proof(row),
            memo.resolve(row, projection, next, {
                source.creatorProofCurrent(row, next)
            }) {
                proof(row)
            }?.proof
        )
        assertTrue(first != source.canonicalShareProjection(row))
    }

    @Test
    fun oldCreatorClickRejectedByVisibilityForegroundAndSnapshot() {
        val row = item('1')
        var revision = 1L
        var current = true
        val source = object : ExpertGuestSource {
            override val canShare = false
            override val creatorProofRevision get() = revision
            override fun creatorProofCurrent(record: ExpertGuestRecipe, revision: Long) =
                current && record == row && revision == this.creatorProofRevision
            override suspend fun recent() = listOf(row)
            override suspend fun guest(record: ExpertGuestRecipe) = error("no provider")
            override fun publicMediaLink(record: ExpertGuestRecipe) = error("no link")
        }
        val thumbnails = ExpertGuestThumbnails(source)
        val old =
            ExpertCreatorPresentation(
                ExpertCreatorReceipt(proof(row), Long.MAX_VALUE),
                ExpertCreatorAvailability.Unknown,
                revision
            )
        assertTrue(canOpenExpertCreator(thumbnails, row, old, true, true))
        val expired = old.copy(receipt = ExpertCreatorReceipt(proof(row), 0L))
        assertTrue(!canOpenExpertCreator(thumbnails, row, expired, true, true))
        assertTrue(!canOpenExpertCreator(thumbnails, row, old, false, true))
        assertTrue(!canOpenExpertCreator(thumbnails, row, old, true, false))
        current = false
        assertTrue(!canOpenExpertCreator(thumbnails, row, old, true, true))
        current = true
        revision++
        assertTrue(!canOpenExpertCreator(thumbnails, row, old, true, true))
    }
}
