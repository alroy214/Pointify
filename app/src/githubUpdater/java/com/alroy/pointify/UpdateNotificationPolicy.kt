package com.alroy.pointify

internal object UpdateNotificationPolicy {
    fun release(
        requested: UpdatePreferences,
        current: UpdatePreferences,
        installed: StableReleaseVersion?,
        latest: AppRelease?,
        installedOfficialPreviewCode: Long? = null
    ): AppRelease? = latest?.takeIf {
        requested == current && current.automatic && current.notify &&
            isNewerRelease(installed, it, installedOfficialPreviewCode)
    }

    // Foreground checks do not opt into the legacy periodic job or notification permission.
    fun foregroundRelease(
        requested: UpdatePreferences,
        current: UpdatePreferences,
        installed: StableReleaseVersion?,
        latest: AppRelease?,
        installedOfficialPreviewCode: Long? = null
    ): AppRelease? = latest?.takeIf {
        current.isCurrentSource(requested) &&
            isNewerRelease(installed, it, installedOfficialPreviewCode)
    }

    private fun isNewerRelease(
        installed: StableReleaseVersion?,
        latest: AppRelease,
        installedOfficialPreviewCode: Long?
    ): Boolean = if (installedOfficialPreviewCode != null) {
        installedOfficialPreviewCode > 0 &&
            (latest.apkVersionCode ?: 0) > installedOfficialPreviewCode &&
            latest.sha256 != null
    } else {
        installed != null && latest.version > installed
    }

    fun identity(
        settings: UpdatePreferences,
        release: AppRelease,
        officialPreview: Boolean
    ): String = when {
        officialPreview -> "official-preview|${release.apkVersionCode}"
        settings.channel == AppReleaseChannel.CUSTOM ->
            "${settings.customSource}|${release.version}"
        else -> release.version.toString()
    }

    fun shouldClear(previous: UpdatePreferences, current: UpdatePreferences): Boolean =
        !current.automatic || !current.notify || !current.isCurrentSource(previous)

    fun afterPermission(
        requested: UpdatePreferences?,
        current: UpdatePreferences,
        granted: Boolean
    ): UpdatePreferences? = current.takeIf { it.automatic && it == requested }
        ?.copy(notify = granted)

    fun canPost(
        alreadyNotified: Boolean,
        permissionGranted: Boolean,
        appNotificationsEnabled: Boolean,
        channelEnabled: Boolean
    ): Boolean = !alreadyNotified && permissionGranted && appNotificationsEnabled && channelEnabled
}
