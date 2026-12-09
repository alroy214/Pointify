package com.alroy.pointify

internal enum class AppReleaseChannel(val prefix: String, val prerelease: Boolean) {
    STABLE("v", false),
    PREVIEW("main-preview-v", true),
    CUSTOM("", false);

    fun version(tag: String, draft: Boolean, pre: Boolean): StableReleaseVersion? {
        if (this == CUSTOM) return null
        return if (!draft && pre == prerelease && tag.startsWith(prefix)) {
            StableReleaseVersion.parse(tag.removePrefix(prefix))
        } else {
            null
        }
    }

    fun tag(version: StableReleaseVersion): String = "$prefix$version"
}
