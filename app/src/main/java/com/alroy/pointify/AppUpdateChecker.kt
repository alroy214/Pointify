package com.alroy.pointify

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object AppUpdateChecker {
    private const val ENDPOINT = "https://api.github.com/repos/alroy214/Pointify/releases/latest"
    private const val RELEASES = "https://github.com/alroy214/Pointify/releases"
    private const val TIMEOUT_MS = 8_000
    private const val MAX_RESPONSE_CHARS = 256 * 1024
    private const val BUFFER_CHARS = 4_096

    const val previewUrl = RELEASES

    suspend fun latest(): StableReleaseVersion = withContext(Dispatchers.IO) {
        val connection = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Pointify-Update-Check")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Release metadata unavailable")
            }
            val response = connection.inputStream.bufferedReader().use { reader ->
                val text = StringBuilder()
                val buffer = CharArray(BUFFER_CHARS)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (text.length + count > MAX_RESPONSE_CHARS) {
                        throw IOException("Release metadata exceeds limit")
                    }
                    text.append(buffer, 0, count)
                }
                text.toString()
            }
            parseRelease(response)
        } finally {
            connection.disconnect()
        }
    }

    internal fun parseRelease(response: String): StableReleaseVersion {
        val release = JSONObject(response)
        if (release.getBoolean("draft") || release.getBoolean("prerelease")) {
            throw IOException("Not a stable release")
        }
        val version = StableReleaseVersion.parseTag(release.getString("tag_name"))
            ?: throw IOException("Unexpected release tag")
        val assets = release.getJSONArray("assets")
        val expectedName = "Pointify.$version.apk"
        if ((0 until assets.length()).none {
                assets.getJSONObject(it).getString("name") == expectedName
            }
        ) {
            throw IOException("Stable application APK missing")
        }
        return version
    }

    fun releaseUrl(version: StableReleaseVersion) = "$RELEASES/tag/v$version"
}
