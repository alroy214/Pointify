package com.alroy.pointify

import java.io.IOException
import org.json.JSONObject

internal object CustomReleaseManifest {
    private const val SCHEMA = 1
    private const val MAX_RELEASES = 100
    private const val TITLE_LIMIT = 200
    private const val NOTES_LIMIT = 12_000
    private const val DATE_LIMIT = 40
    private const val APK_VERSION_NAME_LIMIT = 80
    private const val HISTORY_LIMIT = 12

    fun parse(
        response: String,
        source: String,
        packageName: String = MAIN_UPDATE_PACKAGE
    ): List<AppRelease> {
        val preview = packageName == PREVIEW_UPDATE_PACKAGE
        val manifest = JSONObject(response)
        checkManifest(
            manifest.getInt("schema") == SCHEMA &&
                (packageName == MAIN_UPDATE_PACKAGE || preview) &&
                manifest.getString("packageName") == packageName,
            "Unsupported custom release manifest"
        )
        val entries = manifest.getJSONArray("releases")
        checkManifest(entries.length() <= MAX_RELEASES, "Too many custom releases")
        val releases = (0 until entries.length()).map { index ->
            parseEntry(entries.getJSONObject(index), source, preview)
        }
        checkManifest(
            releases.distinctBy {
                it.apkVersionCode ?: it.version
            }.size == releases.size,
            "Duplicate custom version"
        )
        val sorted = if (preview) {
            releases.sortedByDescending { it.apkVersionCode }
        } else {
            releases.sortedByDescending { it.version }
        }
        return sorted.take(HISTORY_LIMIT)
    }

    private fun parseEntry(entry: JSONObject, source: String, preview: Boolean): AppRelease {
        val version = StableReleaseVersion.parse(entry.getString("version"))
            ?: throw IOException("Invalid custom version")
        val download = validatedUrl(entry.getString("downloadUrl"), "Invalid custom download URL")
        val release =
            validatedUrl(entry.optString("releaseUrl", source), "Invalid custom release URL")
        val size = entry.getLong("bytes")
        checkManifest(size > 0, "Invalid custom APK size")
        val digest = entry.optString("sha256").takeUnless { it.isBlank() || it == "null" }
        val sha = digest?.let(UpdateApkPolicy::sha256)
        checkManifest(digest == null || sha != null, "Invalid custom APK hash")
        val name = if (preview) entry.getString("versionName") else null
        val code = if (preview) entry.getLong("versionCode") else null
        if (preview) {
            checkManifest(
                !name.isNullOrBlank() && name.length <= APK_VERSION_NAME_LIMIT &&
                    code != null && code > 0 && sha != null,
                "Preview manifest needs APK version, build number and SHA-256"
            )
        }
        return AppRelease(
            version,
            entry.optString("title").take(TITLE_LIMIT),
            entry.optString("notes").take(NOTES_LIMIT),
            entry.optString("published").take(DATE_LIMIT),
            size,
            customReleaseUrl = release,
            customDownloadUrl = download,
            sha256 = sha,
            apkVersionName = name,
            apkVersionCode = code
        )
    }
    private fun validatedUrl(value: String, message: String): String =
        CustomUpdateSource.validate(value) ?: throw IOException(message)

    private fun checkManifest(condition: Boolean, message: String) {
        if (!condition) throw IOException(message)
    }
}
