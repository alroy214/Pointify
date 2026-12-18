package com.alroy.pointify.notifications

private const val APP_UPDATE_ID = 6302
private const val ADAPTIVE_SCALING_ID = 1301
private const val ACTIVE_POINTER_ANIMATION_ID = 1302
private const val BACKUP_RESTORE_ID = 6303
private const val UPDATE_DOWNLOAD_ID = 6304

/** Preserve existing Android channel preferences across app updates. */
internal enum class PointifyNotification(val channelId: String, val notificationId: Int) {
    APP_UPDATE("app_updates", APP_UPDATE_ID),
    ADAPTIVE_SCALING("adaptive_display_scaling", ADAPTIVE_SCALING_ID),
    ACTIVE_POINTER_ANIMATION("active_pointer_animation", ACTIVE_POINTER_ANIMATION_ID),
    BACKUP_RESTORE("backup_restore", BACKUP_RESTORE_ID),
    UPDATE_DOWNLOAD("background_downloads", UPDATE_DOWNLOAD_ID)
}
