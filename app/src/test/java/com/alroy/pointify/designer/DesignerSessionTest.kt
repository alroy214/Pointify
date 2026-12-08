package com.alroy.pointify.designer

import kotlinx.coroutines.runBlocking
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
        assertNull(session.state.value.candidate)
        session.close()
    }

    private class FakeProvider : DesignerProvider {
        var generated = 0
        private var status = DesignerAvailability.DOWNLOADABLE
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
            return output
        }

        override fun close() = Unit
    }
}
