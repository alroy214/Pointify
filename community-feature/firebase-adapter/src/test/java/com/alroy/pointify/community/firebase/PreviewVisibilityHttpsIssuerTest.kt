package com.alroy.pointify.community.firebase

import com.alroy.pointify.community.CommunityErasureState
import com.alroy.pointify.community.CommunityVisibilityReview
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewVisibilityHttpsIssuerTest {
    private val origin = URI("https://signed-preview.example.invalid")
    private val nonce = "n".repeat(43)
    private val ticket = "t".repeat(43)
    private val bearer = "fixture.auth.token"

    @Test
    fun exactHttpsOriginIsOptInAndNeverAcceptsCredentialsOrExtraUrlParts() {
        assertNull(PreviewVisibilityHttpsIssuer.create(packagedOrigin = origin, exactApprovedOrigin = origin))
        val wrong = listOf(
            "http://signed-preview.example.invalid", "https://other-preview.example.invalid",
            "https://name@signed-preview.example.invalid", "https://signed-preview.example.invalid:444",
            "https://signed-preview.example.invalid/private", "https://signed-preview.example.invalid?x=1",
            "https://signed-preview.example.invalid#f", "https://127.0.0.1"
        )
        for (value in wrong) {
            assertNull(PreviewVisibilityHttpsIssuer.create(true, URI(value), origin))
        }
        for (value in wrong - "https://other-preview.example.invalid") {
            assertNull(PreviewVisibilityHttpsIssuer.create(true, URI(value), URI(value)))
        }
    }

    @Test
    fun leaseAndCoordinatorSendExactScopedBearerOnlyContract() = runBlocking {
        val user = Any()
        val lease = NativePreviewVisibilitySession(true, { user }, { bearer })
        val wires = mutableListOf<Connection>()
        val issuer = requireNotNull(PreviewVisibilityHttpsIssuer.create(true, origin, origin) { url ->
            Connection(url, when (wires.size) {
                0 -> """{"challenge":"$nonce"}"""
                1 -> """{"ticket":"$ticket"}"""
                else -> error("unknown or retried request")
            }).also { wires += it }
        })
        val proof = PreviewPrivacyProofCall(lease::currentBinding, true, issuer) { value ->
            assertEquals(nonce, value)
            "bounded_fixture_evidence"
        }
        val auth = requireNotNull(proof.authorize(PreviewPrivacyIntent(PreviewPrivacyOperation.Restore, "7")))
        assertEquals(
            listOf("/v2/community/account/visibility/challenge", "/v2/community/account/visibility/issue"),
            wires.map { it.url.path }
        )
        assertEquals("""{"action":"restore","expectedRevision":"7"}""", wires[0].sent.toString("US-ASCII"))
        assertEquals(
            """{"action":"restore","expectedRevision":"7","challenge":"$nonce","evidence":"bounded_fixture_evidence"}""",
            wires[1].sent.toString("US-ASCII")
        )
        for (connection in wires) {
            assertEquals("POST", connection.requestMethod)
            assertEquals("Bearer $bearer", connection.getRequestProperty("Authorization"))
            assertNull(connection.getRequestProperty("X-Pointify-App-Proof"))
            assertFalse(connection.instanceFollowRedirects)
            assertEquals(connection.sent.size(), connection.declaredWriteLength)
            assertTrue(connection.disconnected)
        }
        assertEquals(
            mapOf("Authorization" to "Bearer $bearer", "X-Pointify-App-Proof" to ticket),
            auth.takeHeaders()
        )
        assertNull(auth.takeHeaders())
    }

    @Test
    fun reviewUsesNullInvalidInputsAndUnsafeResponsesFailWithoutRetry() = runBlocking {
        val reply = """{"challenge":"$nonce"}"""
        val wires = mutableListOf<Connection>()
        val issuer = requireNotNull(PreviewVisibilityHttpsIssuer.create(true, origin, origin) { url ->
            Connection(url, reply, code = 302).also { wires += it }
        })
        val review = PreviewPrivacyIntent(PreviewPrivacyOperation.Review)
        assertNull(issuer.begin(PreviewPrivacyIntent(PreviewPrivacyOperation.Hide, "01"), bearer))
        assertNull(issuer.finish(review, bearer, nonce, "space not accepted"))
        assertNull(issuer.begin(review, "bad\nbearer"))
        assertTrue(wires.isEmpty())
        assertNull(issuer.begin(review, bearer))
        assertEquals(1, wires.size)
        assertEquals("""{"action":"review","expectedRevision":null}""", wires.single().sent.toString("US-ASCII"))
        assertEquals(0, wires.single().readCalls)
        val rejected = listOf(
            Connection(origin.toURL(), reply, responseType = "text/html"),
            Connection(origin.toURL(), reply, encoding = "gzip"),
            Connection(origin.toURL(), reply, declaredLength = "81"),
            Connection(origin.toURL(), reply, declaredLength = null),
            Connection(origin.toURL(), reply + "X", declaredLength = reply.length.toString()),
            Connection(origin.toURL(), reply.dropLast(1), declaredLength = reply.length.toString()),
            Connection(origin.toURL(), """{"challenge":"$nonce","challenge":"$nonce"}"""),
            Connection(origin.toURL(), """{"ticket":"$ticket"}""")
        )
        for (connection in rejected) {
            val fails = requireNotNull(PreviewVisibilityHttpsIssuer.create(true, origin, origin) { connection })
            assertNull(fails.begin(review, bearer))
            assertTrue(connection.disconnected)
        }
    }

    @Test
    fun mountedPreviewKeepsControlsOffUntilReviewAndDropsPriorGatewayOnSuspend() = runBlocking {
        var user = Any()
        val untouched = NativePreviewVisibilityMount(
            approved = null,
            currentUser = { error("default-off should never inspect owner") },
            readToken = { error("default-off should never request a token") }
        )
        untouched.setForeground(true)
        assertNull(untouched.gateway.value)

        val wires = mutableListOf<Connection>()
        val issuer = requireNotNull(PreviewVisibilityHttpsIssuer.create(true, origin, origin) { url ->
            val response = when (wires.size) {
                0, 3 -> """{"challenge":"$nonce"}"""
                1, 4 -> """{"ticket":"$ticket"}"""
                2 -> """{"hidden":false,"revision":"7"}"""
                5 -> """{"hidden":true,"revision":"8"}"""
                else -> error("stale gateway sent a request")
            }
            Connection(url, response).also { wires += it }
        })
        val mount = NativePreviewVisibilityMount(
            approved = ApprovedNativePreviewVisibility(issuer) { "opaque_attestation_fixture" },
            currentUser = { user },
            readToken = { bearer }
        )
        mount.setForeground(true)
        val first = requireNotNull(mount.gateway.value)
        assertNull(first.state.value.visibility)
        assertTrue(wires.isEmpty())
        assertTrue(first.refresh())
        val review = CommunityVisibilityReview(false, "7")
        assertEquals(review, first.state.value.visibility)
        assertTrue(first.setCommunityHidden(review, hidden = true))
        assertEquals(CommunityVisibilityReview(true, "8"), first.state.value.visibility)
        assertEquals(CommunityErasureState.Unavailable, first.state.value.erasure)
        assertNull(first.reauthenticateForDeletion())
        assertEquals("GET", wires[2].requestMethod)
        assertEquals(0, wires[2].sent.size())
        assertEquals("POST", wires[5].requestMethod)
        assertEquals("""{"hidden":true,"expectedRevision":"7"}""", wires[5].sent.toString("US-ASCII"))
        for (i in listOf(2, 5)) {
            assertEquals("/v2/community/account/visibility", wires[i].url.path)
            assertEquals(ticket, wires[i].getRequestProperty("X-Pointify-App-Proof"))
            assertEquals("Bearer $bearer", wires[i].getRequestProperty("Authorization"))
        }
        mount.setForeground(false)
        assertNull(mount.gateway.value)
        assertFalse(first.setCommunityHidden(CommunityVisibilityReview(true, "8"), hidden = false))
        user = Any()
        mount.setForeground(true)
        val replacement = requireNotNull(mount.gateway.value)
        assertTrue(first !== replacement)
        assertNull(replacement.state.value.visibility)
        assertEquals(6, wires.size)
    }

    private class Connection(
        url: URL,
        private val response: String,
        private val code: Int = 200,
        private val responseType: String = "application/json",
        private val encoding: String? = null,
        private val declaredLength: String? = response.length.toString()
    ) : HttpsURLConnection(url) {
        val sent = ByteArrayOutputStream()
        var readCalls = 0
            private set
        var disconnected = false
            private set
        val declaredWriteLength: Int get() = fixedContentLength
        override fun connect() = Unit
        override fun disconnect() {
            disconnected = true
        }
        override fun usingProxy(): Boolean = false
        override fun getCipherSuite(): String = "fixture-without-TLS"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getOutputStream() = sent
        override fun getInputStream(): InputStream {
            readCalls++
            return response.byteInputStream(Charsets.US_ASCII)
        }
        override fun getResponseCode(): Int = code
        override fun getContentType(): String = responseType
        override fun getContentEncoding(): String? = encoding
        override fun getHeaderField(name: String?): String? =
            if (name == "Content-Length") declaredLength else null
    }
}
