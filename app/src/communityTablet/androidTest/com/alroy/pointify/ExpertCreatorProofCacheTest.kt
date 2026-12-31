package com.alroy.pointify

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alroy.pointify.community.firebase.ExpertGuestRecipe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
private fun proofRecipe(id: String, digest: String) =
    ExpertGuestRecipe(id, "image/png", digest, 0.5, 0.5)

@RunWith(AndroidJUnit4::class)
class ExpertCreatorProofCacheTest {
    private val alias = "ad0ba6aab6c0b3c0ce02e5294a93dab8"
    private val name = "@pixel_otter_0260"
    private val records = listOf(
        proofRecipe(
            "b4fc9e67d8faee367696a3cb2509f642f4b9cf96a6fac323418d79dc4b6e61aa",
            "cb994b5d502c8f22fda6811898a2e2509ffefd9ed217ccbae39d21d749bed221"
        ),
        proofRecipe(
            "0513ff5b33fa1408f5c783fe61076eba7ba22c31e42d0ad910b65c6e579f372d",
            "3925bc4c869c7ee88caa727c2c9e23798b51b2440e68e43d2094da94867bb41a"
        ),
        proofRecipe(
            "629949f37a7e787f7c0c98c65a967e6afd5ca271b7009dd58bb049be4c170775",
            "f0250309c571b19bd663a568132988a7e74496fdab42f9b1bc797d12bc13f75e"
        )
    )

    private fun proof(record: ExpertGuestRecipe): ExpertSourceCreator = decodeExpertSourceCreator(
        JSONObject().put("publicationId", record.id).put("sha256", record.digest)
            .put("alias", alias).put("name", name),
        record.id,
        record.digest
    )

    private class Fake {
        var creatorSnapshot = 0L
        var count = 0
        var lookup: suspend (ExpertGuestRecipe) -> ExpertSourceCreator? = { null }
        suspend fun creatorProof(record: ExpertGuestRecipe): ExpertSourceCreator? {
            count++
            return lookup(record)
        }
    }

    // These existing observed-public-pair fixtures now exercise the sole
    // production memo rather than the replaced, unbounded-by-time cache.
    private class FixtureCache(scope: CoroutineScope, private val fake: Fake) {
        private val memo = ExpertCreatorProofMemo(scope)
        private var admitted = 0L
        private val projection = "d".repeat(64)

        suspend fun get(record: ExpertGuestRecipe): ExpertSourceCreator? =
            getForSnapshot(record, fake.creatorSnapshot)

        suspend fun getForSnapshot(
            record: ExpertGuestRecipe,
            revision: Long
        ): ExpertSourceCreator? {
            if (revision != fake.creatorSnapshot) return null
            if (revision != admitted) {
                memo.invalidate(revision)
                admitted = revision
            }
            return memo.resolve(record, projection, revision, {
                fake.creatorSnapshot == revision
            }) {
                fake.creatorProof(record)
            }?.proof
        }
    }

    @Test
    fun observedPublicPairsAcceptOnlyTheirExactProof() = runBlocking {
        val fake = Fake().apply { lookup = { proof(it) } }
        val cache = FixtureCache(this, fake)
        records.forEach { assertEquals(name, cache.get(it)?.name) }
        records.forEach { assertEquals(name, cache.get(it)?.name) }
        assertEquals(3, fake.count)
        fake.creatorSnapshot++
        assertEquals(name, cache.get(records[0])?.name)
        assertEquals(4, fake.count)
        fake.creatorSnapshot++
        fake.lookup = { proof(records[0]) }
        assertNull(cache.get(records[1]))
    }

    @Test
    fun tileAndDetailShareSingleLookup() = runBlocking {
        val start = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val fake = Fake().apply {
            lookup = {
                start.complete(Unit)
                finish.await()
                proof(it)
            }
        }
        val cache = FixtureCache(this, fake)
        val tile = async { cache.get(records[0]) }
        start.await()
        val detail = async(start = CoroutineStart.UNDISPATCHED) { cache.get(records[0]) }
        finish.complete(Unit)
        assertEquals(name, tile.await()?.name)
        assertEquals(name, detail.await()?.name)
        assertEquals(1, fake.count)
    }

    @Test
    fun staleSnapshotAndNegativeProofNeverCache() = runBlocking {
        val fake = Fake()
        val cache = FixtureCache(this, fake)
        assertNull(cache.get(records[0]))
        assertNull(cache.get(records[0]))
        assertEquals(2, fake.count)
        fake.lookup = {
            fake.creatorSnapshot++
            proof(it)
        }
        assertNull(cache.get(records[1]))
        fake.lookup = { proof(it) }
        assertEquals(name, cache.get(records[1])?.name)
        assertEquals(4, fake.count)
    }

    @Test
    fun queuedStaleSnapshotCannotCancelCurrentProof() = runBlocking {
        val fake = Fake()
        val cache = FixtureCache(this, fake)
        val staleRevision = fake.creatorSnapshot
        fake.creatorSnapshot++
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        fake.lookup = {
            started.complete(Unit)
            finish.await()
            proof(it)
        }
        val current = async { cache.get(records[0]) }
        started.await()
        // This caller represents a demand captured before the generation changed,
        // admitted only after the newer revision already has a flight.
        assertNull(cache.getForSnapshot(records[0], staleRevision))
        val concurrent = async(start = CoroutineStart.UNDISPATCHED) { cache.get(records[0]) }
        finish.complete(Unit)
        assertEquals(name, current.await()?.name)
        assertEquals(name, concurrent.await()?.name)
        assertEquals(1, fake.count)
    }

    @Test
    fun onlyLastVisibleDemandCancelsFlightAndNextDemandStartsFresh() = runBlocking {
        val fake = Fake()
        val cache = FixtureCache(this, fake)
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        fake.lookup = {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        val tile = async { cache.get(records[0]) }
        started.await()
        val detail = async(start = CoroutineStart.UNDISPATCHED) { cache.get(records[0]) }
        tile.cancelAndJoin()
        assertEquals(false, stopped.isCompleted)
        detail.cancelAndJoin()
        stopped.await()
        fake.lookup = { proof(it) }
        assertEquals(name, cache.get(records[0])?.name)
        assertEquals(2, fake.count)
    }
}
