package com.alroy.pointify

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class AppRelease(
    val version: StableReleaseVersion,
    val title: String,
    val notes: String,
    val published: String,
    val bytes: Long,
    val customReleaseUrl: String? = null,
    val customDownloadUrl: String? = null,
    val sha256: String? = null,
    val apkVersionName: String? = null,
    val apkVersionCode: Long? = null
) {
    val displayVersion get() = apkVersionName ?: version.toString()

    fun releaseUrl(channel: AppReleaseChannel) =
        customReleaseUrl ?: "${AppUpdateChecker.RELEASES}/tag/${channel.tag(version)}"

    fun downloadUrl(channel: AppReleaseChannel) = customDownloadUrl
        ?: "${AppUpdateChecker.RELEASES}/download/${channel.tag(version)}/Pointify.$version.apk"
}

internal class UpdateRateLimited : IOException()

internal object AppUpdateChecker {
    private const val API = "https://api.github.com/repos/alroy214/Pointify/releases"
    const val RELEASES = "https://github.com/alroy214/Pointify/releases"
    const val PREVIEW_URL = RELEASES
    private const val TIMEOUT_MS = 8_000
    private const val MAX_RESPONSE_CHARS = 4 * 1024 * 1024
    private const val BUFFER_CHARS = 4_096
    private const val PAGE_SIZE = 30
    private const val MAX_PAGES = 10
    private const val HISTORY_LIMIT = 12
    private const val TITLE_LIMIT = 200
    private const val NOTES_LIMIT = 12_000
    private const val DATE_LIMIT = 40
    private const val HTTP_RATE_LIMIT = 429

    suspend fun history(
        settings: UpdatePreferences,
        packageName: String = MAIN_UPDATE_PACKAGE,
        allowed: () -> Boolean = { true }
    ): List<AppRelease> = withContext(Dispatchers.IO) {
        requireAllowed(allowed)
        val channel = settings.channel
        if (OfficialPreviewUpdateSource.selected(packageName, channel)) {
            val response = request(OfficialPreviewUpdateSource.URL, allowed)
            return@withContext OfficialPreviewUpdateSource.parse(response)
        }
        if (channel == AppReleaseChannel.CUSTOM) {
            val source = CustomUpdateSource.validate(settings.customSource)
                ?: throw IOException("Invalid custom update source")
            return@withContext CustomReleaseManifest.parse(
                request(source, allowed),
                source,
                packageName
            )
        }
        val found = mutableListOf<AppRelease>()
        for (page in 1..MAX_PAGES) {
            val releases = JSONArray(request("$API?per_page=$PAGE_SIZE&page=$page", allowed))
            for (index in 0 until releases.length()) {
                parseRelease(releases.getJSONObject(index), channel)?.let(found::add)
            }
            if (releases.length() < PAGE_SIZE) break
        }
        found.distinctBy { it.version }.sortedByDescending { it.version }.take(HISTORY_LIMIT)
    }

    private fun requireAllowed(allowed: () -> Boolean) {
        if (!allowed()) throw IOException("Update check no longer permitted")
    }

    private fun request(endpoint: String, allowed: () -> Boolean): String {
        requireAllowed(allowed)
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "Pointify-Update-Check")
            requireAllowed(allowed)
            val status = connection.responseCode
            requireAllowed(allowed)
            if (status == HTTP_RATE_LIMIT ||
                status == HttpURLConnection.HTTP_FORBIDDEN &&
                connection.getHeaderField("X-RateLimit-Remaining") == "0"
            ) {
                throw UpdateRateLimited()
            }
            if (status != HttpURLConnection.HTTP_OK) {
                throw IOException("Release metadata unavailable")
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                readMetadata(it, allowed)
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun readMetadata(reader: java.io.Reader, allowed: () -> Boolean): String {
        val text = StringBuilder()
        val buffer = CharArray(BUFFER_CHARS)
        while (true) {
            requireAllowed(allowed)
            val count = reader.read(buffer)
            requireAllowed(allowed)
            if (count < 0) break
            if (text.length + count > MAX_RESPONSE_CHARS) {
                throw IOException("Release metadata exceeds limit")
            }
            text.append(buffer, 0, count)
        }
        return text.toString()
    }

    internal fun parseRelease(release: JSONObject, channel: AppReleaseChannel): AppRelease? {
        val version = channel.version(
            release.optString("tag_name"),
            release.optBoolean("draft", true),
            release.optBoolean("prerelease", !channel.prerelease)
        ) ?: return null
        val candidate = AppRelease(
            version,
            release.optString("name").take(TITLE_LIMIT),
            release.optString("body").take(NOTES_LIMIT),
            release.optString("published_at").take(DATE_LIMIT),
            0
        )
        return release.optJSONArray("assets")?.let { matchingAsset(it, candidate, channel) }
    }

    private fun matchingAsset(
        assets: JSONArray,
        candidate: AppRelease,
        channel: AppReleaseChannel
    ): AppRelease? {
        val expectedName = "Pointify.${candidate.version}.apk"
        val expectedUrl = candidate.downloadUrl(channel)
        val asset = (0 until assets.length()).asSequence().mapNotNull(assets::optJSONObject)
            .firstOrNull { entry ->
                val matchesLocation = entry.optString("name") == expectedName &&
                    entry.optString("browser_download_url") == expectedUrl
                matchesLocation && entry.optString("state") == "uploaded" &&
                    entry.optLong("size") > 0
            }
        return asset?.let {
            val digest = it.optString("digest").takeUnless { value ->
                value.isBlank() ||
                    value == "null"
            }
            val sha = digest?.let(UpdateApkPolicy::sha256)
            if (digest != null && sha == null) return null
            candidate.copy(bytes = it.optLong("size"), sha256 = sha)
        }
    }
}
