package com.alroy.pointify.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

internal data class PointifyNotice(
    val identity: PointifyNotification,
    val channelName: String,
    val title: String,
    val message: String,
    val icon: Int,
    val priority: Int,
    val destination: Intent,
    val ongoing: Boolean = false
)

internal object PointifyNoticeDispatcher {
    fun granted(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    fun clear(context: Context, identity: PointifyNotification) {
        context.getSystemService(NotificationManager::class.java).cancel(identity.notificationId)
    }

    fun post(context: Context, spec: PointifyNotice): Boolean {
        if (!granted(context)) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() && hasChannel(manager, spec) &&
            postAllowed(context, manager, spec)
    }

    private fun hasChannel(manager: NotificationManager, spec: PointifyNotice): Boolean {
        val id = spec.identity
        manager.createNotificationChannel(
            NotificationChannel(id.channelId, spec.channelName, spec.priority)
        )
        return manager.getNotificationChannel(id.channelId)?.importance
            ?.let { it != NotificationManager.IMPORTANCE_NONE } == true
    }

    private fun postAllowed(
        context: Context,
        manager: NotificationManager,
        spec: PointifyNotice
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val id = spec.identity
        val pending = PendingIntent.getActivity(
            context,
            id.notificationId,
            spec.destination,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(context, id.channelId)
            .setSmallIcon(spec.icon)
            .setContentTitle(spec.title)
            .setContentText(spec.message)
            .setContentIntent(pending)
            .setOngoing(spec.ongoing)
            .setAutoCancel(!spec.ongoing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        return try {
            manager.notify(id.notificationId, notification)
            true
        } catch (_: SecurityException) {
            // The permission may change between the check and post.
            false
        }
    }
}
