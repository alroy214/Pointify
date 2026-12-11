package com.alroy.pointify

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun digest(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).toHexString()
}
