package com.alroy.pointify.community.firebase

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NativeKeystoreEvidenceTest {
    @Test
    fun optInChoosesOnlyTheExactPreviewService() {
        val approved = ApprovedNativePreviewVisibility.APPROVED_ORIGIN
        listOf(null, "", "https://other.example", "$approved/", "$approved?extra=1").forEach {
            assertNull(ApprovedNativePreviewVisibility.forPreviewAsset(it))
        }
        assertNotNull(ApprovedNativePreviewVisibility.forPreviewAsset(approved))
    }

    @Test
    fun hardwareProofBindsChallengeAndCleansUpTheAttempt() = runBlocking {
        val keys = FixtureKeys()
        val challenge = "a".repeat(43)
        val provider = NativeKeystoreEvidence(keys, freshAlias = { "attempt" })
        val evidence = requireNotNull(provider.attest(challenge))

        assertArrayEquals(challenge.toByteArray(), keys.challenge)
        assertArrayEquals(
            ("pointify-preview-keystore-possession-v1\u0000" + challenge).toByteArray(),
            keys.signed
        )
        assertEquals(listOf("attempt"), keys.removed)
        DataInputStream(ByteArrayInputStream(Base64.getUrlDecoder().decode(evidence))).use { data ->
            assertEquals(1, data.readUnsignedByte())
            assertEquals(3, data.readUnsignedByte())
            keys.chain.forEach { expected ->
                val actual = ByteArray(data.readUnsignedShort())
                data.readFully(actual)
                assertArrayEquals(expected, actual)
            }
            val signature = ByteArray(data.readUnsignedShort())
            data.readFully(signature)
            assertArrayEquals(keys.signature, signature)
            assertEquals(-1, data.read())
        }
    }

    @Test
    fun unsupportedHardwareOrFailedCleanupCannotProduceProof() = runBlocking {
        val notHardware = FixtureKeys(supported = false)
        val cleanupFailure = FixtureKeys(cleanup = false)
        assertNull(NativeKeystoreEvidence(notHardware) { "unsupported" }.attest("a".repeat(43)))
        assertNull(NativeKeystoreEvidence(cleanupFailure) { "not-removed" }.attest("a".repeat(43)))
        assertEquals(listOf("unsupported"), notHardware.removed)
        assertEquals(listOf("not-removed"), cleanupFailure.removed)
        assertNull(notHardware.signed)
    }

    private class FixtureKeys(
        private val supported: Boolean = true,
        private val cleanup: Boolean = true
    ) : AttemptKeys {
        var challenge: ByteArray? = null
        var signed: ByteArray? = null
        val removed = mutableListOf<String>()
        val chain = listOf(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3))
        val signature = ByteArray(8) { it.toByte() }

        override fun createHardwareSigningKey(
            alias: String,
            challenge: ByteArray
        ): List<ByteArray>? {
            this.challenge = challenge.copyOf()
            return chain.takeIf { supported }
        }

        override fun sign(alias: String, bytes: ByteArray): ByteArray {
            signed = bytes.copyOf()
            return signature
        }

        override fun remove(alias: String): Boolean {
            removed += alias
            return cleanup
        }
    }
}
