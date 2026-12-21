package com.alroy.pointify

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal data class UpdateApkIdentity(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val currentSigners: Set<String>
)

internal object UpdateApkPolicy {
    private const val MAX_BYTES = 64L * 1024 * 1024
    private const val BUFFER_BYTES = 32 * 1024
    private val shaPattern = Regex("[a-f0-9]{64}")

    fun validSize(bytes: Long) = bytes in 1..MAX_BYTES

    fun sha256(value: String): String? = value.removePrefix("sha256:").takeIf(shaPattern::matches)

    fun matches(
        installed: UpdateApkIdentity,
        candidate: UpdateApkIdentity,
        expected: String
    ): Boolean = mismatch(installed, candidate, expected, null) == null

    fun mismatch(
        installed: UpdateApkIdentity,
        candidate: UpdateApkIdentity,
        expected: String,
        expectedCode: Long?
    ): UpdateFailure? = when {
        candidate.packageName != installed.packageName -> UpdateFailure.PACKAGE_MISMATCH
        candidate.versionName != expected || candidate.versionCode <= installed.versionCode ||
            (expectedCode != null && candidate.versionCode != expectedCode) -> UpdateFailure.VERSION_MISMATCH
        installed.currentSigners.isEmpty() ||
            candidate.currentSigners != installed.currentSigners -> UpdateFailure.SIGNER_MISMATCH
        else -> null
    }

    private fun checkRead(count: Int) {
        if (count <= 0) throw UpdateFailed(UpdateFailure.SIZE_MISMATCH)
    }

    fun copyExact(input: InputStream, output: OutputStream, bytes: Long, expectedSha: String?) {
        if (!validSize(bytes)) throw UpdateFailed(UpdateFailure.SIZE_MISMATCH)
        val digest = expectedSha?.let { MessageDigest.getInstance("SHA-256") }
        var remaining = bytes
        val buffer = ByteArray(BUFFER_BYTES)
        while (remaining > 0) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            checkRead(count)
            output.write(buffer, 0, count)
            digest?.update(buffer, 0, count)
            remaining -= count
        }
        if (input.read() != -1) throw UpdateFailed(UpdateFailure.SIZE_MISMATCH)
        if (digest != null && digest.digest().toHexString() != expectedSha) {
            throw UpdateFailed(UpdateFailure.DIGEST_MISMATCH)
        }
    }
}
