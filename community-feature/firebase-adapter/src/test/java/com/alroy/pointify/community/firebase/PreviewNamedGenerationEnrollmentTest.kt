package com.alroy.pointify.community.firebase

import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewNamedGenerationEnrollmentTest {
    @Test
    fun postsOnlyToTheFixedPreviewHostWithNoBodyAndAcceptsOnlyBound204() = runBlocking {
        var connection: Fake? = null
        val client = PreviewNamedGenerationEnrollment { url ->
            Fake(url, 204).also { connection = it }
        }
        assertTrue(client.enroll("fixture.token.test") { true })
        val sent = checkNotNull(connection)
        assertEquals(
            "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/account/generation",
            sent.url.toString()
        )
        assertEquals("POST", sent.requestMethod)
        assertEquals(0, sent.bytes.size())
        assertFalse(sent.instanceFollowRedirects)
        assertTrue(sent.closed)
        assertEquals("Bearer fixture.token.test", sent.getRequestProperty("Authorization"))
    }

    @Test
    fun doesNotOpenInvalidOrUnboundRequestAndDoesNotFollowRedirects() = runBlocking {
        var opens = 0
        val client = PreviewNamedGenerationEnrollment { url ->
            opens++
            Fake(url, 307)
        }
        assertFalse(client.enroll("bad bearer") { true })
        assertFalse(client.enroll("fixture.token.test") { false })
        assertEquals(0, opens)
        assertFalse(client.enroll("fixture.token.test") { true })
        assertEquals(1, opens)
    }

    private class Fake(url: URL, private val reply: Int) : HttpsURLConnection(url) {
        val bytes = ByteArrayOutputStream()
        var closed = false

        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun connect() = Unit
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate>? = null
        override fun getOutputStream() = bytes
        override fun getResponseCode() = reply
    }
}
