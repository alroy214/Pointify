package com.alroy.pointify.community.firebase

import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class NativeGalleryDeletionContract { Legacy, Gallery }

/** Mirrors the exact server-owned Firebase deployment contract. */
internal fun nativeGalleryDeletionContract(fields: Map<String, Any>?): NativeGalleryDeletionContract? {
    if (fields == mapOf(
            "schema" to 2L, "ownerIndexVersion" to 1L, "writerFenceVersion" to 2L,
            "publicReaderVersion" to 2L, "galleryRetirementVersion" to 1L,
        )
    ) return NativeGalleryDeletionContract.Gallery
    if (fields?.get("schema") == 1L && fields["ownerIndexVersion"] == 1L &&
        fields["writerFenceVersion"] == 1L && fields["publicReaderVersion"] == 1L &&
        !fields.containsKey("galleryRetirementVersion")
    ) return NativeGalleryDeletionContract.Legacy
    return null
}

internal const val NATIVE_GALLERY_ERASURE_ORIGIN = "https://pointify-expert-preview-backup.onrender.com"
private const val RETIREMENT_PATH = "/api/expert/v2/account/erasure/gallery-retirement"
private const val MAX_REPLY_BYTES = 256
private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 65_000

/** Exact finite canonical server response; pending, unknown, extra fields or wrong receipt deny. */
internal fun nativeGalleryCompletionMatches(status: Int, contentType: String?, body: ByteArray, receipt: String): Boolean {
    if (status != 200 || contentType != "application/json" || body.size > MAX_REPLY_BYTES ||
        !NativeSparkErasureWorker.RECEIPT.matches(receipt)
    ) return false
    val commitment = MessageDigest.getInstance("SHA-256").digest(receipt.toByteArray(Charsets.US_ASCII))
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    val expected = "{\"status\":\"complete\",\"receiptSha256\":\"$commitment\"}"
    return body.contentEquals(expected.toByteArray(Charsets.US_ASCII))
}

internal class NativeGalleryErasureClient(private val origin: String) {
    suspend fun complete(token: String, receipt: String): Boolean {
        if (origin != NATIVE_GALLERY_ERASURE_ORIGIN || token.isBlank() || token.length > 8192 ||
            !NativeSparkErasureWorker.RECEIPT.matches(receipt)
        ) return false
        return withContext(Dispatchers.IO) {
            try {
                val connection = URL(origin + RETIREMENT_PATH).openConnection() as HttpsURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = CONNECT_TIMEOUT_MS
                    connection.readTimeout = READ_TIMEOUT_MS
                    connection.requestMethod = "POST"
                    connection.setRequestProperty("Authorization", "Bearer $token")
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("Cache-Control", "no-store")
                    val status = connection.responseCode
                    if (status != 200) return@withContext false
                    val body = connection.inputStream.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(128)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (output.size() + count > MAX_REPLY_BYTES) return@withContext false
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                    nativeGalleryCompletionMatches(status, connection.contentType, body, receipt)
                } finally {
                    connection.disconnect()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
    }
}
