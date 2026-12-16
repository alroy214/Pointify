package com.alroy.pointify

import java.io.IOException

internal object OfficialPreviewUpdateSource {
    const val URL =
        "https://raw.githubusercontent.com/alroy214/Pointify/preview-release-feed/preview.json"
    private const val BUILD_OFFSET = 100_000L
    private val releaseTag = Regex("pointify-pr-[1-9][0-9]*-[1-9][0-9]*-[1-9][0-9]*")

    fun selected(packageName: String, channel: AppReleaseChannel?) =
        packageName == PREVIEW_UPDATE_PACKAGE && channel == AppReleaseChannel.PREVIEW

    fun parse(response: String): List<AppRelease> =
        CustomReleaseManifest.parse(response, URL, PREVIEW_UPDATE_PACKAGE).also { releases ->
            if (!releases.all(::isOfficialRelease)) {
                throw IOException("Invalid official Preview release")
            }
        }

    private fun isOfficialRelease(release: AppRelease): Boolean {
        val versionCode = release.apkVersionCode ?: return false
        val build = versionCode - BUILD_OFFSET
        val version = release.version
        val versionMatches = build > 0 && release.apkVersionName == "$version-preview-$build"
        val integrityPresent = release.sha256 != null && UpdateApkPolicy.validSize(release.bytes)
        val prefix = "${AppUpdateChecker.RELEASES}/tag/"
        val tag = release.customReleaseUrl
            ?.takeIf { it.startsWith(prefix) }
            ?.removePrefix(prefix)
            .orEmpty()
        val filename = "Pointify.$version.Preview.$build.apk"
        val expectedDownload = "${AppUpdateChecker.RELEASES}/download/$tag/$filename"
        val canonicalRelease =
            releaseTag.matches(tag) && release.customDownloadUrl == expectedDownload
        return versionMatches && integrityPresent && canonicalRelease
    }
}
