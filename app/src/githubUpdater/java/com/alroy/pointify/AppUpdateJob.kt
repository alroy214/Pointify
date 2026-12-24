package com.alroy.pointify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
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
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
                context.getString(R.string.updates_system_channel),
                context.getString(R.string.updates_available, release.version.toString()),
                context.getString(R.string.updates_notification_message),
                android.R.drawable.stat_sys_download_done,
                NotificationManager.IMPORTANCE_DEFAULT,
                Intent(context, MainActivity::class.java)
                    .setAction(ForegroundUpdateChecks.OPEN_UPDATES)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        )
        if (posted) store.markNotified(settings, release)
    }
}

/** Optional, foreground-only discovery; no permission request, network enablement or auto download. */
internal object ForegroundUpdateChecks {
    const val OPEN_UPDATES = "com.alroy.pointify.OPEN_APP_UPDATES"
    private const val PREF = "foregroundAutomatic"
    private const val DEBOUNCE_MS = 400L
    private val identity = PointifyNotification.APP_UPDATE

    private fun prefs(context: Context) =
        context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)

    fun canOpen(context: Context): Boolean = AppUpdates.enabled(context)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(PREF, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(PREF, enabled).apply()
        if (enabled) ensureChannel(context) else UpdateNotification.clear(context)
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                identity.channelId,
                context.getString(R.string.updates_system_channel),
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
    }

    private data class Gate(
        val network: Network,
        val revision: String,
        val channel: AppReleaseChannel
    )

    private fun eligible(context: Context): Gate? {
        if (!enabled(context) || !PointifyNoticeDispatcher.granted(context)) return null
        val notifications = context.getSystemService(NotificationManager::class.java)
        val channelAllowed = notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel(identity.channelId)?.importance
                ?.let { it != NotificationManager.IMPORTANCE_NONE } == true
        return if (channelAllowed) {
            eligibleNetwork(context)
        } else {
            null
        }
    }

    private fun eligibleNetwork(context: Context): Gate? {
        val network = validatedNetwork(context) ?: return null
        val settings = AppUpdateStore(context).settings()
        return if (AppUpdates.canUpdate(context, settings.channel)) {
            Gate(network, settings.sourceRevision, settings.channel)
        } else {
            null
        }
    }

    private fun validatedNetwork(context: Context): Network? = try {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        manager.activeNetwork?.takeIf { network ->
            manager.getNetworkCapabilities(network)?.let { caps ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } == true
        }
    } catch (_: SecurityException) {
        null
    }

    private fun changes(context: Context) = callbackFlow<Unit> {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val preferences = prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in setOf(PREF, "sourceRevision", "channel", "customSource")) trySend(Unit)
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }

            override fun onLost(network: Network) {
                trySend(Unit)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities
            ) {
                trySend(Unit)
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        try {
            manager.registerDefaultNetworkCallback(callback)
        } catch (_: SecurityException) {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
            close()
            return@callbackFlow
        }
        trySend(Unit)
        awaitClose {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
            manager.unregisterNetworkCallback(callback)
        }
    }

    // Called from the activity's RESUMED lifecycle only.
    suspend fun observe(context: Context) {
        if (!AppUpdates.enabled(context)) return
        val store = AppUpdateStore(context)
        val old = store.settings()
        if (old.automatic || old.notify) {
            AppUpdateSchedule.refresh(
                context,
                store.save(old.copy(automatic = false, notify = false))
            )
        }
        if (enabled(context)) ensureChannel(context)
        changes(context).map { eligible(context) }.distinctUntilChanged().collectLatest { gate ->
            if (gate == null) return@collectLatest
            delay(DEBOUNCE_MS)
            val job = currentCoroutineContext()[Job] ?: return@collectLatest
            val allowed = { job.isActive && eligible(context) == gate }
            if (!allowed()) return@collectLatest
            try {
                check(context, store, allowed)
            } catch (_: IOException) {
                // A new foreground or network transition can try again.
            } catch (_: JSONException) {
                // Invalid release metadata is never an update offer.
            }
        }
    }

    private suspend fun check(context: Context, store: AppUpdateStore, allowed: () -> Boolean) {
        val settings = store.settings()
        val result = AppUpdates.checkForeground(context, settings, allowed) ?: return
        val installedCode = if (
            OfficialPreviewUpdateSource.selected(context.packageName, settings.channel)
        ) {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        } else {
            null
        }
        val release = UpdateNotificationPolicy.foregroundRelease(
            settings,
            store.settings(),
            StableReleaseVersion.parse(AppUpdates.installedName(context)),
            result.releases.firstOrNull(),
            installedCode
        )
        if (release != null && allowed() && !store.wasNotified(settings, release)) {
            postOffer(context, store, settings, release, allowed)
        }
    }

    private fun postOffer(
        context: Context,
        store: AppUpdateStore,
        settings: UpdatePreferences,
        release: AppRelease,
        allowed: () -> Boolean
    ) {
        val posted = PointifyNoticeDispatcher.post(
            context,
            PointifyNotice(
                identity,
                context.getString(R.string.updates_system_channel),
                context.getString(R.string.updates_available, release.displayVersion),
                context.getString(R.string.updates_notification_message),
                android.R.drawable.stat_sys_download_done,
                NotificationManager.IMPORTANCE_DEFAULT,
                Intent(context, MainActivity::class.java).setAction(OPEN_UPDATES)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        )
        if (posted && allowed()) {
            store.markNotified(settings, release)
        } else if (posted) {
            UpdateNotification.clear(context)
        }
    }
}
