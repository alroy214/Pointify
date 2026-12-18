package com.alroy.pointify

import android.app.DownloadManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.alroy.pointify.notifications.BackgroundWorkNotifications
import com.alroy.pointify.notifications.PointifyNotice
import com.alroy.pointify.notifications.PointifyNoticeDispatcher
import com.alroy.pointify.notifications.PointifyNotification
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal object UpdateDownloadNotifications {
    private val identity = PointifyNotification.UPDATE_DOWNLOAD

    fun running(context: Context): Boolean = post(
        context,
        R.string.download_notice_running,
        android.R.drawable.stat_sys_download,
        ongoing = true
    )

    fun complete(context: Context): Boolean = post(
        context,
        R.string.download_notice_complete,
        android.R.drawable.stat_sys_download_done,
        ongoing = false
    )

    fun clear(context: Context) = PointifyNoticeDispatcher.clear(context, identity)

    private fun post(context: Context, message: Int, icon: Int, ongoing: Boolean): Boolean {
        if (!BackgroundWorkNotifications.enabled(context)) return false
        val channel = context.getString(R.string.download_notice_channel)
        return PointifyNoticeDispatcher.post(
            context,
            PointifyNotice(
                identity,
                channel,
                channel,
                context.getString(message),
                icon,
                NotificationManager.IMPORTANCE_LOW,
                Intent(context, MainActivity::class.java),
                ongoing
            )
        )
    }
}

class UpdateDownloadCompletionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id < 0) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AppUpdateDownload(context.applicationContext).notifyCompletion(id)
            } catch (_: IOException) {
                // If Android's download service is unavailable there is no authoritative status.
            } finally {
                pending.finish()
            }
        }
    }
}
