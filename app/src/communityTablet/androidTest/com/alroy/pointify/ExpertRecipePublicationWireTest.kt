package com.alroy.pointify

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alroy.pointify.community.firebase.ExpertRecipePublicationClient
import java.net.URI
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExpertRecipePublicationWireTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun ownerReviewsAndPublishesThenGuestReadsExactGif() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        // Ordinary Preview tests must not accidentally connect to a fixture or real server.
        assumeTrue(args.getString("pointifyExpertWire") == "true")
        val fixtureCertificate = Base64.getDecoder().decode(
            requireNotNull(args.getString("fixtureCertificate"))
        )
        val oldFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(
            fixtureContext(fixtureCertificate).socketFactory
        )
        try {
            val origin = URI("https://10.0.2.2")
            val client = ExpertRecipePublicationClient(origin) { OWNER to OWNER_TOKEN }
            val guest =
                ExpertRecipePublicationClient(origin) {
                    error("Guest download must not authenticate.")
                }
            val original = client.state(1, OWNER)
            assertEquals("submitted", original.status)
            assertTrue(runCatching { client.dispatch(1, "other-fixture-owner") }.isFailure)
            client.dispatch(1, OWNER)
            client.dispatch(1, OWNER)
            val job = client.state(1, OWNER)
            assertEquals(original.id, job.id)
            assertEquals("ready_for_review", job.status)
            assertTrue(guest.recent().isEmpty())
            val stranger = ExpertRecipePublicationClient(origin) {
                "other-fixture-owner" to
                    STRANGER_TOKEN
            }
            assertTrue(runCatching { stranger.review(job.id) }.isFailure)
            val review = client.review(job.id)
            assertEquals("image/gif", review.mime)
            assertEquals("GIF89a", review.bytes().copyOfRange(0, 6).decodeToString())
            assertTrue(guest.recent().isEmpty())
            val published = client.confirm(review)
            assertEquals(published, client.confirm(review))
            assertEquals(published, client.state(1).publicId)
            val public = guest.recent().single()
            assertEquals(published, public.id)
            assertEquals(review.mime, public.mime)
            assertEquals(review.digest, public.digest)
            assertEquals(review.hotspotX, public.hotspotX, 0.0)
            assertEquals(review.hotspotY, public.hotspotY, 0.0)
            assertArrayEquals(review.bytes(), guest.guest(public))
            verifyGuestExpertCard()
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(oldFactory)
        }
    }

    private fun verifyGuestExpertCard() {
        val card = "community-expert-v2-entry"
        val media = "community-expert-v2-media"
        compose.setContent { MaterialTheme { ExpertGuestGallery("https://10.0.2.2", 0) } }
        compose.waitUntil(12_000) {
            compose.onAllNodesWithTag(card).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag(card).assertIsDisplayed().performClick()
        compose.waitUntil(12_000) {
            compose.onAllNodesWithTag(media).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag(media).assertIsDisplayed()
    }

    private fun fixtureContext(certificate: ByteArray): SSLContext {
        val cert = CertificateFactory.getInstance(
            "X.509"
        ).generateCertificate(certificate.inputStream())
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("isolated-expert-wire", cert)
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        managers.init(trust)
        return SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
    }

    private companion object {
        const val OWNER = "android-wire-owner"
        const val OWNER_TOKEN = "isolated-owner-fixture-token"
        const val STRANGER_TOKEN = "isolated-stranger-fixture-token"
    }
}
