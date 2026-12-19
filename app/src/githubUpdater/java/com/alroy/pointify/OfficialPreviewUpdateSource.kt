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
        val build = (release.apkVersionCode ?: BUILD_OFFSET) - BUILD_OFFSET
        val tag = officialTag(release.customReleaseUrl)
        return hasPinnedBuild(release, build) && tag != null &&
            hasMatchingAsset(release, tag, build)
    }

    private fun hasPinnedBuild(release: AppRelease, build: Long): Boolean {
        val versionMatches =
            build > 0 && release.apkVersionName == "${release.version}-preview-$build"
        val validAsset = release.sha256 != null && UpdateApkPolicy.validSize(release.bytes)
        return versionMatches && validAsset
    }

    private fun officialTag(page: String?): String? {
        val prefix = "${AppUpdateChecker.RELEASES}/tag/"
        return page?.takeIf {
            it.startsWith(prefix)
        }?.removePrefix(prefix)?.takeIf(releaseTag::matches)
    }

    private fun hasMatchingAsset(release: AppRelease, tag: String, build: Long): Boolean {
        val filename = "Pointify.${release.version}.Preview.$build.apk"
        return release.customDownloadUrl == "${AppUpdateChecker.RELEASES}/download/$tag/$filename"
    }
}
