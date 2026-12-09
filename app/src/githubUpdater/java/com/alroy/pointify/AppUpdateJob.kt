package com.alroy.pointify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONException

internal object AppUpdateSchedule {
    private const val JOB_ID = 6301

    fun refresh(context: Context, settings: UpdatePreferences): Boolean {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        scheduler.cancel(JOB_ID)
        if (!AppUpdates.canUpdate(context) || !settings.automatic || !hasValidSource(settings)) {
            return true
        }
        val builder = JobInfo.Builder(JOB_ID, ComponentName(context, AppUpdateJob::class.java))
            .setPersisted(true)
            .setPeriodic(TimeUnit.DAYS.toMillis(settings.frequency.days))
        if (settings.wifiOnly) {
            builder.setRequiredNetwork(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build()
            )
        } else {
            builder.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        }
        return scheduler.schedule(builder.build()) == JobScheduler.RESULT_SUCCESS
    }

    private fun hasValidSource(settings: UpdatePreferences): Boolean =
        settings.channel != AppReleaseChannel.CUSTOM ||
            CustomUpdateSource.validate(settings.customSource) != null
}

class AppUpdateJob : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val store = AppUpdateStore(this)
        val settings = store.settings()
        if (!AppUpdates.canUpdate(this) || !settings.automatic) return false
        running = CoroutineScope(Dispatchers.Main.immediate).launch {
            try {
                val result = AppUpdates.check(this@AppUpdateJob, settings)
                if (store.settings() == settings && settings.notify) {
                    val current = StableReleaseVersion.parse(
                        AppUpdates.installedName(this@AppUpdateJob)
                    )
                    val latest = result.releases.firstOrNull()
                    if (current != null && latest != null && latest.version > current) {
                        UpdateNotification.show(this@AppUpdateJob, store, settings, latest)
                    }
                }
            } catch (_: IOException) {
                // Wait for the next scheduled check, not an immediate retry storm.
            } catch (_: JSONException) {
                // Invalid remote metadata is not an update.
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        running = null
        return false
    }
}

internal object UpdateNotification {
    private const val CHANNEL_ID = "app_updates"
    private const val NOTIFICATION_ID = 6302

    private fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun show(
        context: Context,
        store: AppUpdateStore,
        settings: UpdatePreferences,
        release: AppRelease
    ) {
        if (store.wasNotified(settings, release.version) ||
            !hasNotificationPermission(context)
        ) {
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.updates_title),
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(CHANNEL_ID)?.importance ==
            NotificationManager.IMPORTANCE_NONE
        ) {
            return
        }
        val intent = Intent(context, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(
                context.getString(R.string.updates_available, release.version.toString())
            )
            .setContentText(context.getString(R.string.updates_notification_message))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        store.markNotified(settings, release.version)
    }
}
