package com.alroy.pointify.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.alroy.pointify.R

internal fun ensureAnimationNotificationChannel(context: Context) {
    val kind = PointifyNotification.ACTIVE_POINTER_ANIMATION
    val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
    manager.createNotificationChannel(
        NotificationChannel(
            kind.channelId,
            context.getString(R.string.active_pointer_animation_notification),
            NotificationManager.IMPORTANCE_LOW
        )
    )
}

internal fun animationNotificationSettingsIntent(packageName: String): Intent =
    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        .putExtra(
            Settings.EXTRA_CHANNEL_ID,
            PointifyNotification.ACTIVE_POINTER_ANIMATION.channelId
        )

internal fun openAnimationNotificationSettings(context: Context): Boolean = try {
    ensureAnimationNotificationChannel(context)
    context.startActivity(animationNotificationSettingsIntent(context.packageName))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
