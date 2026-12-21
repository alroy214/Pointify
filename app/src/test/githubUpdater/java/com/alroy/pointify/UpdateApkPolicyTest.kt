package com.alroy.pointify

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateApkPolicyTest {
    private val installed = UpdateApkIdentity("com.alroy.pointify", "1.2.3", 124, setOf("trusted"))

    @Test
    fun requiresExactExpectedPackageVersionAndCurrentSigner() {
        val verified = installed.copy(versionName = "1.2.4", versionCode = 125)
        assertTrue(UpdateApkPolicy.matches(installed, verified, "1.2.4"))
        assertFalse(
            UpdateApkPolicy.matches(installed, verified.copy(packageName = "other"), "1.2.4")
        )
        assertFalse(UpdateApkPolicy.matches(installed, verified, "1.2.5"))
        assertFalse(UpdateApkPolicy.matches(installed, verified.copy(versionCode = 124), "1.2.4"))
        assertFalse(
            UpdateApkPolicy.matches(
                installed,
                verified.copy(currentSigners = setOf("new")),
                "1.2.4"
            )
        )
        assertFalse(
            UpdateApkPolicy.matches(
                installed,
                verified.copy(currentSigners = setOf("trusted", "new")),
                "1.2.4"
            )
        )
        assertFalse(
            UpdateApkPolicy.matches(installed.copy(currentSigners = emptySet()), verified, "1.2.4")
        )
    }

    @Test
    fun copiesOnlyExactBoundedPayload() {
        val data = "pointify".encodeToByteArray()
        val target = ByteArrayOutputStream()
        UpdateApkPolicy.copyExact(data.inputStream(), target, data.size.toLong(), digest(data))
        assertArrayEquals(data, target.toByteArray())
        assertEquals(digest(data), UpdateApkPolicy.sha256("sha256:${digest(data)}"))
    }

    @Test(expected = IOException::class)
    fun rejectsTrailingBytes() {
        UpdateApkPolicy.copyExact(byteArrayOf(1, 2).inputStream(), ByteArrayOutputStream(), 1, null)
    }

    @Test(expected = IOException::class)
    fun rejectsTruncatedBytes() {
        UpdateApkPolicy.copyExact(byteArrayOf(1).inputStream(), ByteArrayOutputStream(), 2, null)
    }

    @Test(expected = IOException::class)
    fun rejectsDigestMismatch() {
        UpdateApkPolicy.copyExact(
            byteArrayOf(1).inputStream(),
            ByteArrayOutputStream(),
            1,
            digest(byteArrayOf(2))
        )
    }

    @Test
    fun diagnosisPreservesTheExactPinnedArchiveChecks() {
        val candidate = installed.copy(versionName = "1.2.4", versionCode = 125)
        assertEquals(null, UpdateApkPolicy.mismatch(installed, candidate, "1.2.4", 125))
        assertEquals(
            UpdateFailure.VERSION_MISMATCH,
            UpdateApkPolicy.mismatch(installed, candidate, "1.2.4", 126)
        )
        assertEquals(
            UpdateFailure.SIGNER_MISMATCH,
            UpdateApkPolicy.mismatch(installed, candidate.copy(currentSigners = emptySet()), "1.2.4", 125)
        )
        assertEquals(
            UpdateFailure.PACKAGE_MISMATCH,
            UpdateApkPolicy.mismatch(installed, candidate.copy(packageName = "other"), "1.2.4", 125)
        )
    }

    @Test
    fun digestAndDescriptorDiagnosesAreDisjointAndContainNoExceptionMessages() {
        val denied = assertThrows(UpdateFailed::class.java) {
            updateStep(UpdateFailure.COPY) {
                updateStep(UpdateFailure.DESCRIPTOR_OPEN) { throw IOException("private path") }
            }
        }
        assertEquals(UpdateFailure.DESCRIPTOR_OPEN, denied.failure)
        assertEquals(null, denied.message)
        assertEquals(null, denied.cause)
        val digestFailure = assertThrows(UpdateFailed::class.java) {
            updateStep(UpdateFailure.COPY) {
                UpdateApkPolicy.copyExact(
                    byteArrayOf(1).inputStream(), ByteArrayOutputStream(), 1, digest(byteArrayOf(2))
                )
            }
        }
        assertEquals(UpdateFailure.DIGEST_MISMATCH, digestFailure.failure)
    }

    @Test
    fun missingProviderRowWaitIsBoundedToRecentEnqueue() {
        assertTrue(UpdateMissingRowPolicy.shouldWait(10_000, 10_000))
        assertTrue(UpdateMissingRowPolicy.shouldWait(10_000, 12_999))
        assertFalse(UpdateMissingRowPolicy.shouldWait(10_000, 13_000))
        assertFalse(UpdateMissingRowPolicy.shouldWait(-1, 10_000))
        assertFalse(UpdateMissingRowPolicy.shouldWait(10_000, 9_999))
    }

    private fun digest(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).toHexString()
}
