package com.alroy.pointify

import java.io.IOException

internal object OfficialPreviewUpdateSource {
    const val URL = "https://raw.githubusercontent.com/alroy214/Pointify/preview-release-feed/preview.json"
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
        if (build <= 0 || release.apkVersionName != "$version-preview-$build" ||
            release.sha256 == null || !UpdateApkPolicy.validSize(release.bytes)
        ) return false
        val prefix = "${AppUpdateChecker.RELEASES}/tag/"
        val page = release.customReleaseUrl ?: return false
        if (!page.startsWith(prefix)) return false
        val tag = page.removePrefix(prefix)
        if (!releaseTag.matches(tag)) return false
        val filename = "Pointify.$version.Preview.$build.apk"
        return release.customDownloadUrl == "${AppUpdateChecker.RELEASES}/download/$tag/$filename"
    }
}
