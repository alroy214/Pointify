package com.alroy.pointify.community.firebase

import java.io.IOException
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Internal Preview-only transport. Neither the caller nor Firebase configuration supplies a URL. */
internal class PreviewNamedGenerationEnrollment(
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }
) {
    suspend fun enroll(token: String, current: () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!BEARER.matches(token) || !current()) return@withContext false
        val connection = open(URI(ENDPOINT).toURL())
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.useCaches = false
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(0)
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Cache-Control", "no-store")
            if (!current()) return@withContext false
            connection.outputStream.use { }
            connection.responseCode == HttpsURLConnection.HTTP_NO_CONTENT && current()
        } catch (_: IOException) {
            false
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val ENDPOINT =
            "https://pointify-expert-preview-backup.onrender.com/api/expert/v2/account/generation"
        const val TIMEOUT_MS = 6_000
        val BEARER = Regex("[A-Za-z0-9._-]{1,8192}")
    }
}
