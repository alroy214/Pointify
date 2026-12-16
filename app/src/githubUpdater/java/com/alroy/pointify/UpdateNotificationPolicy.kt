package com.alroy.pointify

internal object UpdateNotificationPolicy {
    fun release(
        requested: UpdatePreferences,
        current: UpdatePreferences,
        installed: StableReleaseVersion?,
        latest: AppRelease?
    ): AppRelease? = latest?.takeIf {
        requested == current && current.automatic && current.notify &&
            installed != null && it.version > installed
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
