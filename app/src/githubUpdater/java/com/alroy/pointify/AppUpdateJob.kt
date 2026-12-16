package com.alroy.pointify

import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.alroy.pointify.notifications.BackgroundWorkNotifications
import com.alroy.pointify.notifications.PointifyNotice
import com.alroy.pointify.notifications.PointifyNoticeDispatcher
import com.alroy.pointify.notifications.PointifyNotification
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
                val release = UpdateNotificationPolicy.release(
                    settings,
                    store.settings(),
                    StableReleaseVersion.parse(AppUpdates.installedName(this@AppUpdateJob)),
                    result.releases.firstOrNull(),
                    installedOfficialPreviewCode = if (OfficialPreviewUpdateSource.selected(
                            packageName,
                            settings.channel
                        )
                    ) {
                        packageManager.getPackageInfo(packageName, 0).longVersionCode
                    } else {
                        null
                    }
                )
                if (release != null) {
                    UpdateNotification.show(this@AppUpdateJob, store, settings, release)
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
    private val identity = PointifyNotification.APP_UPDATE

    fun clear(context: Context) = PointifyNoticeDispatcher.clear(context, identity)

    fun show(
        context: Context,
        store: AppUpdateStore,
        settings: UpdatePreferences,
        release: AppRelease
    ) {
        if (!BackgroundWorkNotifications.enabled(context) ||
            store.wasNotified(settings, release)
        ) {
            return
        }
        val posted = PointifyNoticeDispatcher.post(
            context,
            PointifyNotice(
                identity,
                context.getString(R.string.updates_title),
                context.getString(R.string.updates_available, release.version.toString()),
                context.getString(R.string.updates_notification_message),
                android.R.drawable.stat_sys_download_done,
                NotificationManager.IMPORTANCE_DEFAULT,
                Intent(context, MainActivity::class.java)
            )
        )
        if (posted) store.markNotified(settings, release)
    }
}
