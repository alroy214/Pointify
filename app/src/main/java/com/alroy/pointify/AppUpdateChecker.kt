package com.alroy.pointify

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object AppUpdateChecker {
    private const val API = "https://api.github.com/repos/alroy214/Pointify/releases"
    private const val RELEASES = "https://github.com/alroy214/Pointify/releases"
    private const val TIMEOUT_MS = 8_000
    private const val MAX_RESPONSE_CHARS = 2 * 1024 * 1024
    private const val BUFFER_CHARS = 4_096
    private const val PAGE_SIZE = 100
    private const val MAX_PAGES = 3

    const val PREVIEW_URL = RELEASES

    suspend fun latest(channel: AppReleaseChannel): StableReleaseVersion? =
        withContext(Dispatchers.IO) {
            when (channel) {
                AppReleaseChannel.STABLE -> parseRelease(
                    JSONObject(request("$API/latest")),
                    channel
                )
                    ?: throw IOException("Stable release metadata unavailable")
                AppReleaseChannel.PREVIEW -> latestMainPreview()
            }
        }

    private fun latestMainPreview(): StableReleaseVersion? {
        var newest: StableReleaseVersion? = null
        for (page in 1..MAX_PAGES) {
            val releases = JSONArray(request("$API?per_page=$PAGE_SIZE&page=$page"))
            for (index in 0 until releases.length()) {
                val version = parseRelease(releases.getJSONObject(index), AppReleaseChannel.PREVIEW)
                if (version != null && (newest == null || version > newest)) newest = version
            }
            if (releases.length() < PAGE_SIZE) break
        }
        return newest
    }

    private fun request(endpoint: String): String {
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Pointify-Update-Check")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Release metadata unavailable")
            }
            return connection.inputStream.bufferedReader().use { reader ->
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
        } finally {
            connection.disconnect()
        }
    }

    internal fun parseRelease(
        release: JSONObject,
        channel: AppReleaseChannel
    ): StableReleaseVersion? {
        val version = channel.version(
            release.getString("tag_name"),
            release.getBoolean("draft"),
            release.getBoolean("prerelease")
        ) ?: return null
        val assets = release.getJSONArray("assets")
        val expectedName = "Pointify.$version.apk"
        return version.takeIf {
            (0 until assets.length()).any { index ->
                assets.getJSONObject(index).getString("name") == expectedName
            }
        }
    }

    fun releaseUrl(channel: AppReleaseChannel, version: StableReleaseVersion) =
        "$RELEASES/tag/${channel.tag(version)}"
}
