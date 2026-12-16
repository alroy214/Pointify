package com.alroy.pointify.designer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DesignerSessionTest {
    @Test
    fun generationRequiresReadyProviderAndReturnsOnlyValidatedCandidate() = runBlocking {
        val provider = FakeProvider()
        val session = DesignerSession(provider)
        session.check()
        assertEquals(DesignerPhase.DOWNLOAD_REQUIRED, session.state.value.phase)
        session.generate("Blue arrow")
        assertNull(session.state.value.candidate)
        assertEquals(0, provider.generated)
        session.download()
        session.generate("Blue arrow")
        assertNotNull(session.state.value.candidate)
        assertEquals(1, provider.generated)
        provider.output = "invalid"
        session.generate("Blue arrow")
        assertEquals(DesignerPhase.FAILED, session.state.value.phase)
        assertEquals(true, session.state.value.noCandidate)
        assertNull(session.state.value.candidate)
        session.close()
    }

    @Test
    fun clearingResultKeepsProviderReadyWithoutGeneratingAgain() = runBlocking {
        val provider = FakeProvider(DesignerAvailability.READY)
        val session = DesignerSession(provider)
        session.generate("Blue arrow")
        assertNotNull(session.state.value.candidate)

        session.clearCandidate()

        assertEquals(DesignerPhase.READY, session.state.value.phase)
        assertNull(session.state.value.candidate)
        assertEquals(1, provider.generated)
        session.close()
    }

    @Test
    fun cancellationRestoresReadyStateAndDoesNotPublishLateCandidate() = runBlocking {
        val provider = FakeProvider()
        val session = DesignerSession(provider)
        session.download()
        session.generate("Blue arrow")
        val previous = session.state.value
        provider.block = true
        val job = launch { session.generate("Green arrow") }
        provider.started.await()
        assertEquals(DesignerPhase.GENERATING, session.state.value.phase)
        assertEquals(previous.candidate, session.state.value.candidate)
        job.cancelAndJoin()
        assertEquals(previous, session.state.value)
        provider.block = false
        session.generate("Green arrow")
        assertEquals(DesignerPhase.READY, session.state.value.phase)
        assertNotNull(session.state.value.candidate)
        session.close()
    }

    @Test
    fun callerDeadlinePreservesPreviousCandidateAndAllowsRetry() = runBlocking {
        val provider = FakeProvider(DesignerAvailability.READY)
        val session = DesignerSession(provider)
        session.generate("Blue arrow")
        val previous = session.state.value
        assertNotNull(previous.candidate)
        provider.block = true

        assertNull(withTimeoutOrNull(500L) { session.generate("Green arrow") })
        assertEquals(2, provider.generated)
        assertEquals(previous, session.state.value)

        provider.block = false
        session.generate("Green arrow")
        assertEquals(3, provider.generated)
        assertEquals(DesignerPhase.READY, session.state.value.phase)
        session.close()
    }

    @Test
    fun unavailableProviderDoesNotGenerateOrDownload() = runBlocking {
        val provider = FakeProvider(DesignerAvailability.UNAVAILABLE)
        val session = DesignerSession(provider)
        session.check()
        session.download()
        session.generate("Blue arrow")
        assertEquals(DesignerPhase.UNAVAILABLE, session.state.value.phase)
        assertEquals(0, provider.generated)
        assertNull(session.state.value.candidate)
        session.close()
    }

    private class FakeProvider(
        private var status: DesignerAvailability = DesignerAvailability.DOWNLOADABLE
    ) : DesignerProvider {
        var generated = 0
        var block = false
        val started = CompletableDeferred<Unit>()
        var output = """
            {"shape":"Arrow","fillRgb":"0000FF","outlineRgb":"FFFFFF",
            "sizeDp":24,"strokeDp":1.5,"opacity":0.85}
        """.trimIndent()

        override suspend fun availability() = status

        override suspend fun download(onProgress: (Long) -> Unit) {
            status = DesignerAvailability.READY
            onProgress(1)
        }

        override suspend fun generate(prompt: String): String {
            generated++
            if (block) {
                started.complete(Unit)
                awaitCancellation()
            }
            return output
        }

        override fun close() = Unit
    }
}
