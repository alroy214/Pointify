package com.alroy.pointify.designer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertCaptionTest {
    @Test
    fun acceptsOnlyOneShortAsciiCaption() {
        assertEquals("a blue dragon", ExpertCaption.parse(" a blue dragon "))
        assertEquals("a red-and-gold dragon", ExpertCaption.parse("a red-and-gold dragon"))
        listOf(
            null,
            "",
            "unsupported",
            "blue dragon\nred bird",
            "<dragon>",
            "blue  dragon",
            "blue dragon.",
            "K dragon",
            "blue\tdragon",
            "word ".repeat(13).trim(),
            "x".repeat(97)
        ).forEach { assertNull(it, ExpertCaption.parse(it)) }
    }

    @Test
    fun onlyAnAlreadyReadyNonGuidedProviderIsInvoked() = runBlocking {
        for (state in DesignerAvailability.entries) {
            val provider = FakeCaptionProvider(state)
            val result = ExpertCaption.suggest(provider, "דרקון כחול")
            if (state == DesignerAvailability.READY) {
                assertEquals("blue dragon", result)
                assertTrue(requireNotNull(provider.request).endsWith("דרקון כחול"))
            } else {
                assertNull(result)
                assertNull(provider.request)
            }
        }
        val guided = FakeCaptionProvider(DesignerAvailability.READY, guided = true)
        assertNull(ExpertCaption.suggest(guided, "blue dragon"))
        assertNull(guided.request)
    }

    @Test
    fun anSdkFailureIsOptionalButCallerCancellationIsNotSwallowed() = runBlocking {
        val unavailable =
            FakeCaptionProvider(DesignerAvailability.READY, failure = IllegalStateException())
        assertNull(ExpertCaption.suggest(unavailable, "blue dragon"))
        val cancelled =
            FakeCaptionProvider(DesignerAvailability.READY, failure = CancellationException())
        assertTrue(
            runCatching { ExpertCaption.suggest(cancelled, "blue dragon") }
                .exceptionOrNull() is CancellationException
        )
    }

    private class FakeCaptionProvider(
        private val status: DesignerAvailability,
        override val guided: Boolean = false,
        private val failure: Exception? = null
    ) : DesignerProvider {
        var request: String? = null

        override suspend fun availability() = status

        override suspend fun download(onProgress: (Long) -> Unit) = error("Must not download")

        override suspend fun generate(prompt: String): String {
            request = prompt
            failure?.let { throw it }
            return "blue dragon"
        }

        override fun close() = Unit
    }
}
