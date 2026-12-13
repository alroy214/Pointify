package com.alroy.pointify.community.firebase

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewPrivacyProofTest {
    @Test
    fun defaultOffOrMissingProviderNeverRequestsCredentials() = runBlocking {
        val harness = Harness()
        assertNull(harness.call(enabled = false).authorize(hide))
        assertNull(harness.call(attestor = null).authorize(hide))
        assertNull(harness.call(issuer = null).authorize(hide))
        harness.binding = null
        assertNull(harness.call().authorize(hide))
        assertTrue(harness.events.isEmpty())
    }

    @Test
    fun approvedSequenceUsesSameBearerChallengeAndIntentAndHeadersAreOneUse() = runBlocking {
        val harness = Harness()
        val prepared = checkNotNull(harness.call().authorize(hide))
        assertEquals(listOf("firebase", "begin", "attest", "finish"), harness.events)
        assertEquals(
            mapOf("Authorization" to "Bearer synthetic-firebase", "X-Pointify-App-Proof" to "synthetic-ticket"),
            prepared.takeHeaders(),
        )
        assertNull(prepared.takeHeaders())
    }

    @Test
    fun accountReplacementAfterAnySuspendOrBeforeSendingDiscardsProof() = runBlocking {
        for (step in listOf("firebase", "begin", "attest", "finish")) {
            val harness = Harness().apply { replaceAt = step }
            assertNull(harness.call().authorize(hide))
            assertEquals(step, harness.events.last())
        }
        val harness = Harness()
        val prepared = checkNotNull(harness.call().authorize(hide))
        harness.binding = PreviewPrivacyBinding { "same-text-is-not-same-generation" }
        assertNull(prepared.takeHeaders())
    }

    @Test
    fun proofCannotBeChallengeRawProviderOrBearerAndCancellationPropagates() = runBlocking {
        for (ticket in listOf(null, "synthetic-challenge", "synthetic-attestation", "synthetic-firebase", "invalid newline\n")) {
            val harness = Harness().apply { response = ticket }
            assertNull(harness.call().authorize(hide))
        }
        val harness = Harness()
        var propagated = false
        try {
            harness.call(attestor = PreviewChallengeAttestor { throw CancellationException() }).authorize(hide)
        } catch (_: CancellationException) {
            propagated = true
        }
        assertTrue(propagated)
        assertEquals(listOf("firebase", "begin"), harness.events)
    }

    @Test
    fun invalidRevisionAndMismatchedReviewShapeStopBeforeProvider() = runBlocking {
        val harness = Harness()
        for (revision in listOf(null, "", "01", "1e1", "-1", "١", "9223372036854775807")) {
            assertNull(harness.call().authorize(PreviewPrivacyIntent(PreviewPrivacyOperation.Restore, revision)))
        }
        assertNull(harness.call().authorize(PreviewPrivacyIntent(PreviewPrivacyOperation.Review, "0")))
        assertTrue(harness.events.isEmpty())
    }

    private class Harness : PreviewPrivacyProofIssuer, PreviewChallengeAttestor {
        val events = mutableListOf<String>()
        var binding: PreviewPrivacyBinding? = PreviewPrivacyBinding { mark("firebase"); "synthetic-firebase" }
        var response: String? = "synthetic-ticket"
        var replaceAt: String? = null

        fun call(
            enabled: Boolean = true,
            issuer: PreviewPrivacyProofIssuer? = this,
            attestor: PreviewChallengeAttestor? = this,
        ) = PreviewPrivacyProofCall({ binding }, enabled, issuer, attestor)

        override suspend fun begin(intent: PreviewPrivacyIntent, firebaseIdToken: String): String {
            assertEquals(hide, intent)
            assertEquals("synthetic-firebase", firebaseIdToken)
            mark("begin")
            return "synthetic-challenge"
        }

        override suspend fun attest(challenge: String): String {
            assertEquals("synthetic-challenge", challenge)
            mark("attest")
            return "synthetic-attestation"
        }

        override suspend fun finish(
            intent: PreviewPrivacyIntent,
            firebaseIdToken: String,
            challenge: String,
            providerEvidence: String,
        ): String? {
            assertEquals(hide, intent)
            assertEquals("synthetic-firebase", firebaseIdToken)
            assertEquals("synthetic-challenge", challenge)
            assertEquals("synthetic-attestation", providerEvidence)
            mark("finish")
            return response
        }

        private fun mark(step: String) {
            events += step
            if (step == replaceAt) binding = PreviewPrivacyBinding { "synthetic-firebase" }
        }
    }

    private companion object {
        val hide = PreviewPrivacyIntent(PreviewPrivacyOperation.Hide, "12")
    }
}
