package com.alroy.pointify.notifications

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import com.alroy.pointify.MainActivity
import com.alroy.pointify.R

internal object BackupRestoreNotice {
    const val OPEN_BACKUP = "com.alroy.pointify.action.OPEN_BACKUP_SETTINGS"
    private const val STORE = "backup_notification_preferences"
    private const val OPT_IN = "restore_result"
    private val identity = PointifyNotification.BACKUP_RESTORE

    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getBoolean(OPT_IN, false)

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
            .putBoolean(OPT_IN, enabled).apply()
        if (!enabled) PointifyNoticeDispatcher.clear(context, identity)
    }

    fun shouldPost(enabled: Boolean, foreground: Boolean): Boolean = enabled && !foreground

    @Synchronized
    fun completed(context: Context, foreground: Boolean, restored: Boolean) {
        if (!shouldPost(enabled(context), foreground)) return
        val destination = Intent(context, MainActivity::class.java)
            .setAction(OPEN_BACKUP)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val message = if (restored) R.string.backup_restored else R.string.backup_restore_failed
        PointifyNoticeDispatcher.post(
            context,
            PointifyNotice(
                identity,
                context.getString(R.string.backup_title),
                context.getString(R.string.backup_notice_result),
                context.getString(message),
                android.R.drawable.stat_sys_download_done,
                NotificationManager.IMPORTANCE_LOW,
                destination
            )
        )
    }
}
