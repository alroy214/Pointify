package com.alroy.pointify.nanosandbox

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NanoSessionTest {
    private val valid = """{"shape":"Arrow","fillRgb":"8B5CF6","outlineRgb":"FFFFFF","sizeDp":24,"strokeDp":1.5,"opacity":0.85}"""

    private class Fake : NanoProvider {
        var status = Availability.READY
        var result: String? = null
        var failDownload = false
        var cancelGeneration = false
        var requests = 0
        override suspend fun availability() = status
        override suspend fun modelName() = "fake"
        override suspend fun download(onProgress: (Long) -> Unit) {
            onProgress(42)
            if (failDownload) error("fake download error")
            status = Availability.READY
        }
        override suspend fun generate(prompt: String): String? {
            requests++
            if (cancelGeneration) throw CancellationException("fake")
            return result
        }
        override fun close() = Unit
    }

    @Test fun unavailableDoesNotGenerate() = runBlocking {
        val fake = Fake().apply { status = Availability.UNAVAILABLE }
        val snapshots = mutableListOf<NanoSnapshot>()
        val session = NanoSession(fake)
        session.check { snapshots.add(it) }
        session.generate("purple arrow") { snapshots.add(it) }
        assertEquals(NanoState.Unavailable, snapshots.last().state)
        assertEquals(0, fake.requests)
    }

    @Test fun validThenInvalidPreservesCandidate() = runBlocking {
        val fake = Fake().apply { result = valid }
        val snapshots = mutableListOf<NanoSnapshot>()
        val session = NanoSession(fake)
        session.generate("purple arrow") { snapshots.add(it) }
        val candidate = snapshots.last().candidate
        assertNotNull(candidate)
        fake.result = "invalid"
        session.generate("retry") { snapshots.add(it) }
        assertEquals(NanoState.InvalidCandidate, snapshots.last().state)
        assertEquals(candidate, snapshots.last().candidate)
    }

    @Test fun downloadAndFailure() = runBlocking {
        val fake = Fake().apply { status = Availability.DOWNLOADABLE }
        val snapshots = mutableListOf<NanoSnapshot>()
        val session = NanoSession(fake)
        session.download { snapshots.add(it) }
        assertTrue(snapshots.any { it.state == NanoState.Downloading(42, true) })
        assertEquals(NanoState.Ready("fake"), snapshots.last().state)
        fake.status = Availability.DOWNLOADABLE
        fake.failDownload = true
        session.download { snapshots.add(it) }
        assertEquals(NanoState.Failed(NanoStage.DOWNLOAD, "IllegalStateException"), snapshots.last().state)
    }

    @Test fun cancellationIsNotAProviderFailure() = runBlocking {
        val fake = Fake().apply { cancelGeneration = true }
        val snapshots = mutableListOf<NanoSnapshot>()
        try {
            NanoSession(fake).generate("arrow") { snapshots.add(it) }
            fail("Expected cancellation")
        } catch (e: CancellationException) {
            assertEquals(NanoState.Cancelled, snapshots.last().state)
            assertNull(snapshots.last().candidate)
        }
    }
}
