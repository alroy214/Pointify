package com.alroy.pointify

import java.io.IOException
import org.json.JSONObject

internal object CustomReleaseManifest {
    private const val SCHEMA = 1
    private const val MAX_RELEASES = 100
    private const val TITLE_LIMIT = 200
    private const val NOTES_LIMIT = 12_000
    private const val DATE_LIMIT = 40
    private const val HISTORY_LIMIT = 12

    fun parse(response: String, source: String): List<AppRelease> {
        val manifest = JSONObject(response)
        if (manifest.getInt("schema") != SCHEMA ||
            manifest.getString("packageName") != "com.alroy.pointify"
        ) {
            throw IOException("Unsupported custom release manifest")
        }
        val entries = manifest.getJSONArray("releases")
        if (entries.length() > MAX_RELEASES) throw IOException("Too many custom releases")
        val releases = (0 until entries.length()).map { index ->
            parseEntry(entries.getJSONObject(index), source)
        }
        if (releases.distinctBy { it.version }.size != releases.size) {
            throw IOException("Duplicate custom version")
        }
        return releases.sortedByDescending { it.version }.take(HISTORY_LIMIT)
    }

    private fun parseEntry(entry: JSONObject, source: String): AppRelease {
        val version = StableReleaseVersion.parse(entry.getString("version"))
            ?: throw IOException("Invalid custom version")
        val download = CustomUpdateSource.validate(entry.getString("downloadUrl"))
            ?: throw IOException("Invalid custom download URL")
        val release = CustomUpdateSource.validate(entry.optString("releaseUrl", source))
            ?: throw IOException("Invalid custom release URL")
        val size = entry.getLong("bytes")
        if (size <= 0) throw IOException("Invalid custom APK size")
        return AppRelease(
            version, entry.optString("title").take(TITLE_LIMIT),
            entry.optString("notes").take(NOTES_LIMIT),
            entry.optString("published").take(DATE_LIMIT), size,
            customReleaseUrl = release, customDownloadUrl = download
        )
    }
}
