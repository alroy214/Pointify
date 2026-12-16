package com.alroy.pointify

import java.io.IOException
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
    ): Boolean =
        candidate.packageName == installed.packageName && candidate.versionName == expected &&
            candidate.versionCode > installed.versionCode &&
            installed.currentSigners.isNotEmpty() &&
            candidate.currentSigners == installed.currentSigners

    private fun checkRead(count: Int) {
        if (count <= 0) throw IOException("Incomplete update")
    }

    fun copyExact(input: InputStream, output: OutputStream, bytes: Long, expectedSha: String?) {
        if (!validSize(bytes)) throw IOException("Invalid update length")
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
        if (input.read() != -1 ||
            (digest != null && digest.digest().toHexString() != expectedSha)
        ) {
            throw IOException("Update integrity check failed")
        }
    }
}
